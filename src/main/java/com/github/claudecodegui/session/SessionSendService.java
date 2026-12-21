package com.github.claudecodegui.session;

import com.github.claudecodegui.cli.CliSessionTitleService;
import com.github.claudecodegui.cli.common.CliPromptContexts;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.config.ModelRegistryConfig;
import com.github.claudecodegui.config.ProviderRuntimePolicy;
import com.github.claudecodegui.config.RuntimePolicyConfig;
import com.github.claudecodegui.i18n.ClaudeCodeGuiBundle;
import com.github.claudecodegui.notifications.ClaudeNotifier;
import com.github.claudecodegui.provider.common.MessageCallback;
import com.github.claudecodegui.service.PendingInteractionDiagnosticsService;
import com.github.claudecodegui.session.normalize.MessageNormalizers;
import com.github.claudecodegui.session.runtime.*;
import com.github.claudecodegui.settings.CodemossSettingsService;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Owns message-send orchestration while ClaudeSession remains the public session facade.
 */
public class SessionSendService {
    public static final String CODEX_FAST_SERVICE_TIER = "fast";

    private static final Logger LOG = Logger.getInstance(SessionSendService.class);

    private final Project project;
    private final SessionState state;
    private final SessionCallbackFacade callbackFacade;
    private final MessageParser messageParser;
    private final MessageMerger messageMerger;
    private final Gson gson;
    private final SessionContextService contextService;
    private final SessionRuntimeRouter runtimeRouter;
    private final CliSessionTitleService cliTitleService;
    private final PendingInteractionDiagnosticsService pendingInteractionDiagnosticsService;
    private volatile long responseStatusTurnStartedAtMillis = 0L;

    public SessionSendService(
            Project project,
            SessionState state,
            SessionCallbackFacade callbackFacade,
            MessageParser messageParser,
            MessageMerger messageMerger,
            Gson gson,
            SessionContextService contextService
    ) {
        this.project = project;
        this.state = state;
        this.callbackFacade = callbackFacade;
        this.messageParser = messageParser;
        this.messageMerger = messageMerger;
        this.gson = gson;
        this.contextService = contextService;
        this.runtimeRouter = new SessionRuntimeRouter(project);
        if (project != null && !Disposer.tryRegister(project, runtimeRouter)) {
            runtimeRouter.dispose();
        }
        this.cliTitleService = new CliSessionTitleService();
        this.pendingInteractionDiagnosticsService = project == null
                ? null
                : project.getService(PendingInteractionDiagnosticsService.class);
    }

    public void prepareContextCollector(EditorContextCollector contextCollector) {
        contextCollector.setPsiContextEnabled(state.isPsiContextEnabled());
        contextCollector.setAutoOpenFileEnabled(readAutoOpenFileEnabled());
    }

    public void interruptRuntime(String provider, String channelId, String tabId) {
        // runtime 维度已消除(SDK 调用模式已移除):interrupt 直接按 provider 路由,不再先解析 runtime。
        runtimeRouter.interrupt(ProviderType.fromString(provider), tabId != null ? tabId : channelId);
    }

    public void cleanupRuntimeTab(String tabId) {
        runtimeRouter.disposeTab(tabId);
    }

    public SessionNegotiatedCapabilities getSessionCapabilities(String tabId, String provider) {
        return runtimeRouter.capabilities(tabId, provider);
    }

    /**
     * steer(B1 mid-turn 注入):向运行中的 CLI 会话注入一条排队消息。
     * 返回 null = 无会话/通道不支持(降级队列派发);非 null future 异步结算交付状态。
     */
    public CompletableFuture<com.github.claudecodegui.cli.SteerOutcome> steerRuntime(
            String provider, String channelId, String tabId, String message) {
        return runtimeRouter.steer(ProviderType.fromString(provider), tabId != null ? tabId : channelId, message);
    }

    /** Release all resources owned by this session send service. */
    public void dispose() {
        cliTitleService.dispose();
        runtimeRouter.dispose();
    }

    public void updateSessionStateForSend(ClaudeSession.Message userMessage, String normalizedInput) {
        state.addMessage(userMessage);
        callbackFacade.notifyMessageUpdate(state.getMessages());

        if (state.getSummary() == null) {
            String baseSummary = (userMessage.content != null && !userMessage.content.isEmpty())
                    ? userMessage.content
                    : normalizedInput;
            String newSummary = baseSummary.length() > 45 ? baseSummary.substring(0, 45) + "..." : baseSummary;
            state.setSummary(newSummary);
            callbackFacade.notifySummaryReceived(newSummary);
        }

        state.updateLastModifiedTime();
        state.setError(null);
        state.setBusy(true);
        state.setLoading(true);
        state.setQueueDisplayState(ClaudeSession.SessionCallback.QueueDisplayState.PROCESSING);
        state.setQueueAheadCount(0);
        ClaudeNotifier.setWaiting(project);
        callbackFacade.notifyStateChange(state.isBusy(), state.isLoading(), state.getError());
        callbackFacade.notifyQueueDisplayStateChanged(state.getQueueDisplayState(), state.getQueueAheadCount());
        responseStatusTurnStartedAtMillis = System.currentTimeMillis();
        callbackFacade.notifyResponsePhase(AssistantResponseStatusPayload.forProvider(
                AssistantResponsePhase.QUEUED,
                state.getProvider(),
                responseStatusTurnStartedAtMillis
        ));
    }

    public static String resolveEffectivePermissionMode(String provider, String requestedMode, String sessionMode) {
        String resolvedMode = normalizeRequestedPermissionMode(sessionMode);
        if (resolvedMode == null) {
            resolvedMode = requestedMode;
        }
        if (resolvedMode == null) {
            resolvedMode = CommonConstants.PERMISSION_MODE_DEFAULT;
        }

        // Codex 与纯 CLI provider(grok/kimi/pi/opencode/dsh/minimax)没有 Claude 的 plan 模式等价物,
        // plan 统一降级为 default(与前端 normalizeCliPermissionMode / ModeSelect 的
        // NATIVE_PLAN_MODE_PROVIDERS 双保险,两端的 plan 名单须同步修改)。
        // 例外:omp 的 "plan" 是 model role(`omp --model plan`)而非 Claude plan 模式,保留原值;
        // gemini 的 agy 原生支持只读 plan 姿态(`agy --mode plan`),同样保留。
        if (CommonConstants.PERMISSION_MODE_PLAN.equals(resolvedMode)
                && !CommonConstants.PROVIDER_CLAUDE.equals(provider)
                && !CommonConstants.PROVIDER_OMP.equals(provider)
                && !CommonConstants.PROVIDER_GEMINI.equals(provider)) {
            return CommonConstants.PERMISSION_MODE_DEFAULT;
        }
        // Native auto review is limited to Claude/Codex; grok keeps its internal
        // auto-approve alias, the remaining CLI providers downgrade auto to default.
        if (CommonConstants.PERMISSION_MODE_AUTO.equals(resolvedMode)
                && !CommonConstants.PROVIDER_CLAUDE.equals(provider)
                && !CommonConstants.PROVIDER_CODEX.equals(provider)
                && !CommonConstants.PROVIDER_GROK.equals(provider)) {
            return CommonConstants.PERMISSION_MODE_DEFAULT;
        }
        return resolvedMode;
    }

    public static String normalizeRequestedPermissionMode(String mode) {
        if (mode == null) {
            return null;
        }
        String trimmed = mode.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if ("autoEdit".equals(trimmed)) {
            return "acceptEdits";
        }
        if (SessionState.isValidPermissionMode(trimmed)) {
            return trimmed;
        }
        LOG.warn("[ModeSync][Backend] Invalid requested permissionMode ignored: " + mode);
        return null;
    }

    public static String getCodexRuntimeAccessError(String accessMode) {
        if (CodemossSettingsService.CODEX_RUNTIME_ACCESS_MANAGED.equals(accessMode)
                || CodemossSettingsService.CODEX_RUNTIME_ACCESS_CLI_LOGIN.equals(accessMode)) {
            return null;
        }
        return ClaudeCodeGuiBundle.message("error.codexLocalAccessNotAuthorized");
    }

    /**
     * sendMessageToProvider with an optional per-message DSH agent preset
     * (per-message preset switching — upstream v0.5.4). Non-blank presets are
     * persisted into {@link SessionState} before the send; the DSH runtime
     * reads the effective preset from there when building its CLI args.
     */
    public CompletableFuture<Void> sendMessageToProvider(
            String channelId,
            String input,
            List<ClaudeSession.Attachment> attachments,
            JsonObject openedFilesJson,
            String externalAgentPrompt,
            List<String> fileTagPaths,
            String requestedPermissionMode,
            String requestedDshPreset
    ) {
        if (requestedDshPreset != null && !requestedDshPreset.trim().isEmpty()) {
            state.setDshPreset(requestedDshPreset);
        }
        return sendMessageToProvider(
                channelId,
                input,
                attachments,
                openedFilesJson,
                externalAgentPrompt,
                fileTagPaths,
                requestedPermissionMode
        );
    }

    public CompletableFuture<Void> sendMessageToProvider(
            String channelId,
            String input,
            List<ClaudeSession.Attachment> attachments,
            JsonObject openedFilesJson,
            String externalAgentPrompt,
            List<String> fileTagPaths,
            String requestedPermissionMode
    ) {
        String agentPrompt = externalAgentPrompt;
        if (agentPrompt == null) {
            agentPrompt = getAgentPrompt();
            LOG.info("[Agent] Using agent from global setting (fallback)");
        } else {
            LOG.info("[Agent] Using agent from message (per-tab selection)");
        }

        String currentProvider = state.getProvider();
        // SDK 已移除,send 恒走 CLI;CONNECTING/MCP_SYNCING 由 CliSession.send 内部按真实边界
        // 自报(buildGatewayConfig 前后),此处不再预发 CONNECTING,避免 CLI 路径 CONNECTING 双发闪烁。
        String sessionModeBeforeSend = state.getPermissionMode();
        String normalizedRequestedMode = normalizeRequestedPermissionMode(requestedPermissionMode);
        String effectivePermissionMode = resolveEffectivePermissionMode(
                currentProvider,
                normalizedRequestedMode,
                sessionModeBeforeSend
        );

        LOG.info(
                "[ModeSync][Backend] provider=" + currentProvider
                        + ", requested=" + (normalizedRequestedMode != null ? normalizedRequestedMode : "(none)")
                        + ", session=" + (sessionModeBeforeSend != null ? sessionModeBeforeSend : "(none)")
                        + ", effective=" + effectivePermissionMode
        );

        // CLI 标题生成所需的首轮判据:send 前 sessionId 为空即新会话首轮。
        // 首轮 CLI 的 sessionId 是流解析后才确定的,故 post-success 时从 state 重新读取权威值。
        final String sessionIdBeforeSend = state.getSessionId();
        final boolean isProviderSendable = isProviderSendable(currentProvider);

        CompletableFuture<Void> future;
        if (CommonConstants.PROVIDER_CLAUDE.equals(currentProvider)) {
            // Claude 走专属 ClaudeMessageHandler(streaming-json 协议 + 附件/图片富处理)。
            future = sendToClaude(channelId, input, attachments, openedFilesJson, agentPrompt,
                    effectivePermissionMode);
        } else if (CommonConstants.PROVIDER_CODEX.equals(currentProvider)) {
            future = sendToCodex(
                    channelId,
                    input,
                    attachments,
                    openedFilesJson,
                    agentPrompt,
                    fileTagPaths,
                    effectivePermissionMode
            );
        } else {
            // OpenCode / Grok / Kimi / Pi 均经各自 CliSession 把上游 CLI 输出归一为统一 MSG_* 协议,
            // 共用 CodexMessageHandler + buildCodexContextAppend + passthrough normalizer。
            // 修复:此前 else 兜底走 sendToClaude 且硬编码 PROVIDER_CLAUDE,致 Grok/Kimi/Pi
            // 静默按 Claude 解析(模型/runtime/normalizer 全错位)——发出去的是 grok run,
            // 回流却按 Claude streaming-json 归一,且 modelSelection/runtimeKey 全挂 CLAUDE。
            future = sendToCodexProtocolProvider(
                    currentProvider,
                    channelId,
                    input,
                    attachments,
                    openedFilesJson,
                    agentPrompt,
                    fileTagPaths,
                    effectivePermissionMode
            );
        }

        // provider 无关的统一 post-turn 钩子:仅在 CLI 首轮成功后 fire-and-forget 触发标题生成。
        // 全部 CLI provider 共用同一 CliSessionTitleService,内部判 CLI+首轮+配置;
        // provider 相关差异(原生标题门控 / 落盘仅 claude)由服务内部按 provider 处理。
        // 标题输入剥除注入上下文(Opened Files 等),避免注入段稀释 Haiku 对用户真实意图的提取。
        return future.whenComplete((result, ex) -> {
            if (ex != null) {
                return;
            }
            cliTitleService.maybeGenerateTitle(
                    isProviderSendable,
                    currentProvider,
                    sessionIdBeforeSend == null,
                    CliPromptContexts.stripInjectedContext(input),
                    state.getSessionId(),
                    state.getCwd(),
                    callbackFacade);
        });
    }

    private CompletableFuture<Void> sendToCodex(
            String channelId,
            String input,
            List<ClaudeSession.Attachment> attachments,
            JsonObject openedFilesJson,
            String agentPrompt,
            List<String> fileTagPaths,
            String effectivePermissionMode
    ) {
        // 绑定当前运行时会话 epoch:运行时切换后(见 ModelProviderHandler 旋转 epoch),
        // 旧 Codex 进程的回调会因 epoch 不匹配被 CodexMessageHandler 丢弃(防串台,与 Claude 侧一致)。
        long responseTurnEpoch = state.beginResponseTurn();
        String accessMode = CodemossSettingsService.CODEX_RUNTIME_ACCESS_INACTIVE;
        try {
            accessMode = CodemossSettingsService.getInstance().getCodexRuntimeAccessMode();
        } catch (Exception e) {
            LOG.warn("[Codex] Failed to resolve runtime access mode: " + e.getMessage());
        }

        String accessError = getCodexRuntimeAccessError(accessMode);
        if (accessError != null) {
            new CodexMessageHandler(
                    state,
                    callbackFacade.getCallbackHandler(),
                    state.getRuntimeSessionEpoch(),
                    responseTurnEpoch
            ).onError(accessError);
            return CompletableFuture.completedFuture(null);
        }

        String contextAppend = contextService.buildCodexContextAppend(openedFilesJson, fileTagPaths);
        String finalInput = (input != null ? input : "") + contextAppend;

        ProviderType providerType = resolveProvider(CommonConstants.PROVIDER_CODEX);
        RuntimeKey key = new RuntimeKey(
                CommonConstants.PROVIDER_CODEX,
                channelId,
                channelId,
                state.getRuntimeSessionEpoch()
        );
        ModelRegistryConfig.ResolvedModelSelection codexModelSelection =
                resolveModelSelection(CommonConstants.PROVIDER_CODEX, state.getModel());
        Boolean thinkingOutputEnabled = readThinkingOutputEnabled();
        SessionRequest request = new SessionRequest(
                key,
                providerType,
                finalInput,
                state.getSessionId(),
                state.getCwd(),
                attachments,
                openedFilesJson,
                fileTagPaths,
                agentPrompt,
                effectivePermissionMode,
                state.getModel(),
                codexModelSelection.actualModel(),
                state.getReasoningEffort(),
                state.getCodexServiceTier(),
                state.getPermissionSessionId(),
                null,
                null,
                thinkingOutputEnabled,
                Map.of(),
                responseTurnEpoch
        );

        PendingInteractionDiagnosticsService.Source diagnosticsSource = registerToolDiagnosticsSource();
        CodexMessageHandler handler = new CodexMessageHandler(
                state,
                callbackFacade.getCallbackHandler(),
                state.getRuntimeSessionEpoch(),
                responseTurnEpoch,
                toolDiagnosticsObserver(diagnosticsSource)
        );
        return sendWithToolDiagnostics(
                request, CommonConstants.PROVIDER_CODEX, handler, diagnosticsSource);
    }

    /**
     * Codex 协议族通用发送路径:OpenCode / Grok / Kimi / Pi 均经各自 CliSession
     * (OpenCodeCliSession / GrokCliSession / KimiCliSession / PiCliSession)把上游 CLI 输出
     * 归一为同一 MSG_* schema(session_id/stream_start/content_delta/thinking_delta/usage/
     * stream_end/error 等),故共用 CodexMessageHandler + buildCodexContextAppend + passthrough
     * normalizer(MessageNormalizers 已为四家注册透传归一化器)。无需各建独立 handler。
     * 绑定运行时会话 epoch,旧进程回调因 epoch 不匹配被丢弃(防串台,与 Claude/Codex 一致)。
     */
    private CompletableFuture<Void> sendToCodexProtocolProvider(
            String provider,
            String channelId,
            String input,
            List<ClaudeSession.Attachment> attachments,
            JsonObject openedFilesJson,
            String agentPrompt,
            List<String> fileTagPaths,
            String effectivePermissionMode
    ) {
        long responseTurnEpoch = state.beginResponseTurn();

        // 复用 provider 中性的上下文构造(workspace/module/file);buildCodexContextAppend 实为通用,
        // 并非 Codex 专有——openedFilesJson/fileTagPaths 派生的项目结构上下文对 Codex 协议族同样有效。
        String contextAppend = contextService.buildCodexContextAppend(openedFilesJson, fileTagPaths);
        String finalInput = (input != null ? input : "") + contextAppend;

        ProviderType providerType = resolveProvider(provider);
        RuntimeKey key = new RuntimeKey(
                provider,
                channelId,
                channelId,
                state.getRuntimeSessionEpoch()
        );
        ModelRegistryConfig.ResolvedModelSelection modelSelection =
                resolveModelSelection(provider, state.getModel());
        Boolean thinkingOutputEnabled = readThinkingOutputEnabled();
        SessionRequest request = new SessionRequest(
                key,
                providerType,
                finalInput,
                state.getSessionId(),
                state.getCwd(),
                attachments,
                openedFilesJson,
                fileTagPaths,
                agentPrompt,
                effectivePermissionMode,
                state.getModel(),
                modelSelection.actualModel(),
                state.getReasoningEffort(),
                null,
                state.getPermissionSessionId(),
                null,
                null,
                thinkingOutputEnabled,
                Map.of(),
                responseTurnEpoch
        );

        PendingInteractionDiagnosticsService.Source diagnosticsSource = registerToolDiagnosticsSource();
        CodexMessageHandler handler = new CodexMessageHandler(
                state,
                callbackFacade.getCallbackHandler(),
                state.getRuntimeSessionEpoch(),
                responseTurnEpoch,
                toolDiagnosticsObserver(diagnosticsSource)
        );
        return sendWithToolDiagnostics(request, provider, handler, diagnosticsSource);
    }

    private CompletableFuture<Void> sendToClaude(
            String channelId,
            String input,
            List<ClaudeSession.Attachment> attachments,
            JsonObject openedFilesJson,
            String agentPrompt,
            String effectivePermissionMode
    ) {
        LOG.debug("[SessionSendService][DIAG] sendToClaude called, attachments="
                + (attachments == null ? "NULL" : attachments.size()));
        LOG.debug(String.format(
                "[ClaudeImageDiag][SessionSendService] sendToClaude route: provider=%s, sessionId=%s, attachments=%s",
                state.getProvider(), state.getSessionId() != null ? state.getSessionId() : "(new)",
                attachments == null ? "NULL" : attachments.size()));
        if (attachments != null) {
            for (int i = 0; i < attachments.size(); i++) {
                ClaudeSession.Attachment att = attachments.get(i);
                LOG.debug("[SessionSendService][DIAG] att[" + i + "]: fileName=" + att.fileName
                        + ", localPath=" + att.localPath
                        + ", data=" + (att.data != null ? att.data.length() + "chars" : "null"));
                LOG.debug(String.format(
                        "[ClaudeImageDiag][SessionSendService] att[%d]: fileName=%s, mediaType=%s, localPath=%s, resourceUrl=%s, data=%s",
                        i, att.fileName, att.mediaType, att.localPath, att.resourceUrl,
                        att.data != null ? att.data.length() + "chars" : "null"));
            }
        }
        long responseTurnEpoch = state.beginResponseTurn();

        Boolean streaming = readStreamingEnabled();
        final String runtimeSessionEpoch = state.getRuntimeSessionEpoch();
        final String currentModel = state.getModel();
        final ModelRegistryConfig.ResolvedModelSelection modelSelection =
                resolveModelSelection(CommonConstants.PROVIDER_CLAUDE, currentModel);
        final Boolean thinkingOutputEnabled = readThinkingOutputEnabled();
        LOG.info("[Lifecycle] sendToClaude sessionId=" + (state.getSessionId() != null ? state.getSessionId() : "(new)")
                + ", epoch=" + runtimeSessionEpoch
                + ", cwd=" + state.getCwd()
                + ", model=" + currentModel
                + ", actualModel=" + (modelSelection.actualModel() != null ? modelSelection.actualModel() : "(registry-fallback)"));

        ProviderType providerType = resolveProvider(CommonConstants.PROVIDER_CLAUDE);
        SessionRequest request = new SessionRequest(
                new RuntimeKey(CommonConstants.PROVIDER_CLAUDE, channelId, channelId, runtimeSessionEpoch),
                providerType,
                input,
                state.getSessionId(),
                state.getCwd(),
                attachments,
                openedFilesJson,
                List.of(),
                agentPrompt,
                effectivePermissionMode,
                currentModel,
                modelSelection.actualModel(),
                state.getReasoningEffort(),
                null,
                state.getPermissionSessionId(),
                streaming,
                null, // disableThinking 废弃:思考预算改由 reasoning effort 控制,三 provider 统一 null(思考区开关下沉为显示控制,见 SessionCallbackAdapter/TurnPushGate)
                thinkingOutputEnabled,
                Map.of(),
                responseTurnEpoch
        );

        PendingInteractionDiagnosticsService.Source diagnosticsSource = registerToolDiagnosticsSource();
        ClaudeMessageHandler handler = new ClaudeMessageHandler(
                project,
                state,
                callbackFacade.getCallbackHandler(),
                messageParser,
                messageMerger,
                gson,
                state.getRuntimeSessionEpoch(),
                responseTurnEpoch,
                CodemossSettingsService.getInstance(),
                toolDiagnosticsObserver(diagnosticsSource)
        );
        return sendWithToolDiagnostics(
                request, CommonConstants.PROVIDER_CLAUDE, handler, diagnosticsSource);
    }

    private PendingInteractionDiagnosticsService.Source registerToolDiagnosticsSource() {
        return pendingInteractionDiagnosticsService == null
                ? PendingInteractionDiagnosticsService.noopSource()
                : pendingInteractionDiagnosticsService.registerSource();
    }

    private MessageBlockContract.ToolDiagnosticsObserver toolDiagnosticsObserver(
            PendingInteractionDiagnosticsService.Source diagnosticsSource
    ) {
        return diagnostics -> diagnosticsSource.update(
                new PendingInteractionDiagnosticsService.Snapshot(
                        0,
                        diagnostics.pendingToolCalls(),
                        diagnostics.orphanToolResults()));
    }

    private CompletableFuture<Void> sendWithToolDiagnostics(
            SessionRequest request,
            String provider,
            MessageCallback handler,
            PendingInteractionDiagnosticsService.Source diagnosticsSource
    ) {
        try {
            return runtimeRouter.send(request, MessageNormalizers.forProvider(provider, handler))
                    .whenComplete((result, error) -> diagnosticsSource.close())
                    .thenApply(result -> null);
        } catch (RuntimeException error) {
            diagnosticsSource.close();
            throw error;
        }
    }

    /**
     * 解析 provider 并按路由策略检查其已启用(SDK 调用模式已移除,runtime 维度已消除,
     * 仅保留 provider enabled 防御语义)。provider 未启用/未知时抛 IllegalStateException。
     */
    private ProviderType resolveProvider(String provider) {
        ProviderType providerType = ProviderType.fromString(provider);
        RuntimePolicyConfig policy = CodemossSettingsService.getInstance().getRuntimePolicy();
        RuntimePolicyConfig effectivePolicy = policy != null
                ? policy.mergeWithDefaults()
                : RuntimePolicyConfig.getDefault();
        ProviderRuntimePolicy providerPolicy = effectivePolicy.of(providerType);
        if (providerPolicy == null || !providerPolicy.enabled()) {
            throw new IllegalStateException("Provider disabled/unknown: " + providerType.value());
        }
        return providerType;
    }

    /**
     * 判断给定 provider 是否可发送(provider 有效且按路由策略已启用)。供 CLI 标题生成钩子使用:
     * 解析失败时保守返回 false(不触发标题,与原 isCliRuntime 行为一致)。
     */
    private boolean isProviderSendable(String provider) {
        try {
            resolveProvider(provider);
            return true;
        } catch (Exception e) {
            LOG.warn("[CliTitle] Failed to resolve provider for title trigger, skipping: " + e.getMessage());
            return false;
        }
    }

    private ModelRegistryConfig.ResolvedModelSelection resolveModelSelection(String provider, String selectedModel) {
        try {
            return CodemossSettingsService.getInstance()
                    .getModelRegistry()
                    .resolveModelSelection(provider, selectedModel);
        } catch (Exception e) {
            LOG.warn("[ModelRegistry] Failed to resolve selected model, falling back to request model: "
                    + e.getMessage());
            return ModelRegistryConfig.getDefault().resolveModelSelection(provider, selectedModel);
        }
    }

    private boolean readAutoOpenFileEnabled() {
        try {
            String projectPath = project.getBasePath();
            if (projectPath != null) {
                CodemossSettingsService settingsService = CodemossSettingsService.getInstance();
                boolean autoOpenFileEnabled = settingsService.getAutoOpenFileEnabled(projectPath);
                LOG.info("[EditorContext] Auto open file enabled: " + autoOpenFileEnabled);
                return autoOpenFileEnabled;
            }
        } catch (Exception e) {
            LOG.warn("[EditorContext] Failed to read autoOpenFileEnabled setting: " + e.getMessage());
        }
        return false;
    }

    private Boolean readStreamingEnabled() {
        Boolean streaming = null;
        try {
            String projectPath = project.getBasePath();
            if (projectPath != null) {
                CodemossSettingsService settingsService = CodemossSettingsService.getInstance();
                streaming = settingsService.getStreamingEnabled(projectPath);
                LOG.info("[Streaming] Read streaming config: " + streaming);
            }
        } catch (Exception e) {
            LOG.warn("[Streaming] Failed to read streaming config: " + e.getMessage());
        }
        return streaming;
    }

    private Boolean readThinkingOutputEnabled() {
        try {
            String projectPath = project.getBasePath();
            if (projectPath != null) {
                CodemossSettingsService settingsService = CodemossSettingsService.getInstance();
                boolean enabled = settingsService.getShowThinkingEnabled(projectPath);
                LOG.info("[Thinking] Read show thinking config: " + enabled);
                return enabled;
            }
        } catch (Exception e) {
            LOG.warn("[Thinking] Failed to read show thinking config, defaulting to enabled: " + e.getMessage());
        }
        return Boolean.TRUE;
    }

    private String getAgentPrompt() {
        try {
            CodemossSettingsService settingsService = CodemossSettingsService.getInstance();
            String selectedAgentId = settingsService.getSelectedAgentId();
            LOG.info("[Agent] Checking selected agent ID: " + (selectedAgentId != null ? selectedAgentId : "null"));

            if (selectedAgentId != null && !selectedAgentId.isEmpty()) {
                JsonObject agent = settingsService.getAgent(selectedAgentId);
                if (agent != null && agent.has("prompt") && !agent.get("prompt").isJsonNull()) {
                    String agentPrompt = agent.get("prompt").getAsString();
                    String agentName = agent.has("name") ? agent.get("name").getAsString() : "Unknown";
                    LOG.info("[Agent] ✓ Found agent: " + agentName);
                    LOG.debug("[Agent] ✓ Prompt length: " + agentPrompt.length() + " chars");
                    LOG.debug("[Agent] ✓ Prompt preview: "
                            + (agentPrompt.length() > 100 ? agentPrompt.substring(0, 100) + "..." : agentPrompt));
                    return agentPrompt;
                }
                LOG.info("[Agent] ✗ Agent found but no prompt configured");
            } else {
                LOG.info("[Agent] ✗ No agent selected");
            }
        } catch (Exception e) {
            LOG.warn("[Agent] ✗ Failed to get agent prompt: " + e.getMessage());
        }
        return null;
    }

    public static String normalizeRequestedCodexServiceTier(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if ("fast".equalsIgnoreCase(trimmed) || "priority".equalsIgnoreCase(trimmed)) {
            return CODEX_FAST_SERVICE_TIER;
        }
        if ("normal".equalsIgnoreCase(trimmed)
                || "standard".equalsIgnoreCase(trimmed)
                || "default".equalsIgnoreCase(trimmed)
                || "none".equalsIgnoreCase(trimmed)) {
            return null;
        }
        LOG.warn("[Codex] Invalid fast mode/service tier ignored: " + value);
        return null;
    }

    public static String resolveEffectiveCodexServiceTier(String requestedValue, String sessionValue) {
        String requested = normalizeRequestedCodexServiceTier(requestedValue);
        if (requested != null) {
            return requested;
        }
        if (isExplicitCodexStandardMode(requestedValue)) {
            return null;
        }

        String session = normalizeRequestedCodexServiceTier(sessionValue);
        return session;
    }

    public static boolean isExplicitCodexStandardMode(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        return "normal".equalsIgnoreCase(trimmed)
                || "standard".equalsIgnoreCase(trimmed)
                || "default".equalsIgnoreCase(trimmed)
                || "none".equalsIgnoreCase(trimmed);
    }
}
