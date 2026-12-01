package com.github.claudecodegui.session.runtime;

import com.github.claudecodegui.cli.CliSendRequest;
import com.github.claudecodegui.cli.CliSessionManager;
import com.github.claudecodegui.cli.common.CliConstants;
import com.github.claudecodegui.settings.CodemossSettingsService;
import com.github.claudecodegui.provider.common.MessageCallback;
import com.github.claudecodegui.provider.common.CliResult;

import java.util.concurrent.CompletableFuture;

/**
 * Gemini(Antigravity CLI,agy)runtime 适配器。
 * 将 SessionRequest 转换为 CliSendRequest,委托给 CliSessionManager
 * (后者路由到 GeminiCliSessionFactory→ChannelCliSession)。
 * 对称 {@link OmpCliSessionRuntime}/{@link PiCliSessionRuntime}。
 */
public class GeminiCliSessionRuntime implements SessionRuntime {

    private final CliSessionManager cliManager;

    public GeminiCliSessionRuntime(CliSessionManager cliManager) {
        this.cliManager = cliManager;
    }

    @Override
    public ProviderType provider() {
        return ProviderType.GEMINI;
    }

    @Override
    public CompletableFuture<CliResult> send(SessionRequest req, MessageCallback callback) {
        CliSendRequest cliReq = toCliSendRequest(req);
        return cliManager.send(cliReq, callback);
    }

    @Override
    public void interrupt(String tabId) {
        cliManager.interrupt(tabId, ProviderType.GEMINI.value());
    }

    @Override
    public void disposeTab(String tabId) {
        cliManager.disposeTab(tabId);
    }

    static CliSendRequest toCliSendRequest(SessionRequest req) {
        String tabId = req.key().tabId();
        // 每回合注入空闲收割静默窗口;ai-bridge 侧 0 = 关闭,缺省 30 分钟。
        java.util.Map<String, String> extraEnv = new java.util.HashMap<>(
                req.env() != null ? req.env() : java.util.Map.of());
        extraEnv.put(CliConstants.ENV_GEMINI_IDLE_REAP_MINUTES,
                String.valueOf(CodemossSettingsService.getInstance().getGeminiIdleReapMinutes()));
        return new CliSendRequest(
                tabId,
                ProviderType.GEMINI.value(),
                req.message(),
                req.sessionId(),
                req.cwd(),
                req.attachments(),
                req.openedFiles(),
                req.fileTagPaths(),
                req.agentPrompt(),
                req.permissionMode(),
                req.model(),
                req.actualModel(),
                req.reasoningEffort(),
                req.codexServiceTier(),
                req.permissionSessionId(),
                req.thinkingOutputEnabled(),
                java.util.Collections.unmodifiableMap(extraEnv),
                req.key().runtimeSessionEpoch(),
                req.responseTurnEpoch()
        );
    }
}
