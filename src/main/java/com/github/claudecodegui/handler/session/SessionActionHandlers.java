package com.github.claudecodegui.handler.session;

import com.github.claudecodegui.config.ProviderRuntimePolicy;
import com.github.claudecodegui.config.RuntimePolicyConfig;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.notifications.ClaudeNotifier;
import com.github.claudecodegui.session.ClaudeSession;
import com.github.claudecodegui.session.SessionState;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.AttachmentStorageService;
import com.github.claudecodegui.util.GsonHolder;
import com.github.claudecodegui.util.PlatformUtils;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Session action handlers container.
 * Holds shared logic for session message handling (send, interrupt, restart).
 */
public class SessionActionHandlers {

    private static final Logger LOG = Logger.getInstance(SessionActionHandlers.class);

    private final HandlerContext context;
    private final com.github.claudecodegui.session.SideQuestionService sideQuestionService;

    public SessionActionHandlers(HandlerContext context) {
        this.context = context;
        this.sideQuestionService = new com.github.claudecodegui.session.SideQuestionService(
                context::getCurrentProvider,
                context::getCurrentModel,
                this::determineWorkingDirectory,
                com.github.claudecodegui.mcp.McpGatewayService.getInstance(context.getProject()),
                json -> context.dispatchEvent(
                        com.github.claudecodegui.protocol.DownstreamEvent.SIDE_QUESTION_RESULT.value(), json));
    }

    // --- Response-handling methods (called by typed handlers) ---

    void handleSendMessage(String content) {
        // [FIX] Parse JSON format to extract text, agent info and file tags
        String prompt;
        String agentPrompt = null;
        List<String> fileTagPaths = null;
        String requestedPermissionMode = null;
        try {
            Gson gson = GsonHolder.GSON;
            JsonObject payload = gson.fromJson(content, JsonObject.class);
            prompt = payload != null && payload.has("text") && !payload.get("text").isJsonNull()
                             ? payload.get("text").getAsString()
                             : content; // Fallback to raw content if not JSON

            // Extract agent prompt from the message
            if (payload != null && payload.has("agent") && !payload.get("agent").isJsonNull()) {
                JsonObject agent = payload.getAsJsonObject("agent");
                if (agent.has("prompt") && !agent.get("prompt").isJsonNull()) {
                    agentPrompt = agent.get("prompt").getAsString();
                    String agentName = agent.has("name") ? agent.get("name").getAsString() : "Unknown";
                    LOG.info("[SessionActionHandlers] Using agent from message: " + agentName);
                }
            }

            // [FIX] Extract file tags from the message (for Codex context injection)
            if (payload != null && payload.has("fileTags") && payload.get("fileTags").isJsonArray()) {
                JsonArray fileTagsArray = payload.getAsJsonArray("fileTags");
                fileTagPaths = new ArrayList<>();
                for (int i = 0; i < fileTagsArray.size(); i++) {
                    JsonObject fileTag = fileTagsArray.get(i).getAsJsonObject();
                    if (fileTag.has("absolutePath") && !fileTag.get("absolutePath").isJsonNull()) {
                        fileTagPaths.add(fileTag.get("absolutePath").getAsString());
                    }
                }
                if (!fileTagPaths.isEmpty()) {
                    LOG.info("[SessionActionHandlers] Extracted " + fileTagPaths.size() + " file tags for context injection");
                }
            }

            // Legacy compatibility only. Normal webview sends do not use permissionMode;
            // SessionSendService resolves session mode before requested mode.
            if (payload != null && payload.has("permissionMode") && !payload.get("permissionMode").isJsonNull()) {
                String mode = payload.get("permissionMode").getAsString();
                if (SessionState.isValidPermissionMode(mode)) {
                    requestedPermissionMode = mode;
                } else {
                    LOG.warn("[SessionActionHandlers] Ignoring invalid permissionMode from payload: " + mode);
                }
            }

        } catch (Exception e) {
            // If parsing fails, treat content as plain text (backward compatibility)
            LOG.debug("[SessionActionHandlers] Message is plain text, not JSON: " + e.getMessage());
            prompt = content;
        }

        final String finalPrompt = prompt;
        final String finalAgentPrompt = agentPrompt;
        final List<String> finalFileTagPaths = fileTagPaths;
        final String finalRequestedPermissionMode = requestedPermissionMode;
        ClaudeSession currentSession = context.getSession();
        LOG.debug(String.format(
                "[CliConcurrencyDiag][SessionActionHandlers] accepted send_message: provider=%s, cliMode=%s, sessionId=%s, channelId=%s, promptChars=%d, thread=%s",
                currentSession != null ? currentSession.getProvider() : context.getCurrentProvider(),
                isCliModeActive(),
                currentSession != null ? currentSession.getSessionId() : "(none)",
                currentSession != null ? currentSession.getChannelId() : "(none)",
                finalPrompt.length(),
                Thread.currentThread().getName()));

        CompletableFuture.runAsync(() -> {
            long dispatchStartNanos = System.nanoTime();
            String currentWorkingDir = determineWorkingDirectory();
            String previousCwd = context.getSession().getCwd();

            if (!currentWorkingDir.equals(previousCwd)) {
                context.getSession().setCwd(currentWorkingDir);
                LOG.info("[SessionActionHandlers] Updated working directory: " + currentWorkingDir);
            }

            // Capture project for use in async callbacks
            var project = context.getProject();
            if (project != null) {
                ClaudeNotifier.setWaiting(project);
            }

            // [FIX] Pass agent prompt and file tags directly to session
            LOG.info(String.format(
                    "[CliConcurrencyDiag][SessionActionHandlers] invoking session.send: provider=%s, cliMode=%s, sessionId=%s, channelId=%s, elapsedMs=%d, thread=%s",
                    context.getSession().getProvider(),
                    isCliModeActive(),
                    context.getSession().getSessionId(),
                    context.getSession().getChannelId(),
                    (System.nanoTime() - dispatchStartNanos) / 1_000_000,
                    Thread.currentThread().getName()));
            context.getSession().send(finalPrompt, finalAgentPrompt, finalFileTagPaths,
                    finalRequestedPermissionMode)
                .thenRun(() -> {
                })
                .exceptionally(ex -> {
                    LOG.error("Failed to send message", ex);
                    ApplicationManager.getApplication().invokeLater(() -> {
                        context.callJavaScript("addErrorMessage", context.escapeJs("发送失败: " + ex.getMessage()));
                    });
                    return null;
                    });
        }, AppExecutorUtil.getAppExecutorService());
    }

    void handleSendMessageWithAttachments(String content) {
        try {
            Gson gson = GsonHolder.GSON;
            JsonObject payload = gson.fromJson(content, JsonObject.class);
            String text = payload != null && payload.has("text") && !payload.get("text").isJsonNull()
                                  ? payload.get("text").getAsString()
                                  : "";

            List<ClaudeSession.Attachment> atts = new ArrayList<>();
            if (payload != null && payload.has("attachments") && payload.get("attachments").isJsonArray()) {
                JsonArray arr = payload.getAsJsonArray("attachments");
                LOG.debug("[ClaudeImageDiag][SessionActionHandlers] received attachment payload: count=" + arr.size() + ", textChars=" + text.length());
                String provider = context.getSession() != null ? context.getSession().getProvider() : context.getCurrentProvider();
                String currentSessionId = context.getSession() != null ? context.getSession().getSessionId() : null;
                String runtimeEpoch = context.getSession() != null ? context.getSession().getRuntimeSessionEpoch() : null;
                String sessionKey = currentSessionId != null && !currentSessionId.isBlank()
                        ? currentSessionId
                        : "epoch-" + (runtimeEpoch != null && !runtimeEpoch.isBlank() ? runtimeEpoch : System.currentTimeMillis());
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject a = arr.get(i).getAsJsonObject();
                    String fileName = a.has("fileName") && !a.get("fileName").isJsonNull()
                                              ? a.get("fileName").getAsString()
                                              : ("attachment-" + System.currentTimeMillis());
                    String mediaType = a.has("mediaType") && !a.get("mediaType").isJsonNull()
                                               ? a.get("mediaType").getAsString()
                                               : "application/octet-stream";
                    String data = a.has("data") && !a.get("data").isJsonNull()
                                          ? a.get("data").getAsString()
                                          : "";
                    LOG.debug(String.format(
                            "[ClaudeImageDiag][SessionActionHandlers] payload att[%d]: fileName=%s, mediaType=%s, dataChars=%d, provider=%s, sessionKey=%s",
                            i, fileName, mediaType,
                            data != null ? data.length() : 0,
                            provider, sessionKey));
                    ClaudeSession.Attachment attachment = new ClaudeSession.Attachment(fileName, mediaType, data);
                    if (mediaType.startsWith("image/") && !data.isBlank()) {
                        AttachmentStorageService.PersistedAttachment persisted = AttachmentStorageService.getInstance()
                                .persistImageAttachment(provider, sessionKey, fileName, mediaType, data);
                        if (persisted != null) {
                            attachment.localPath = persisted.localPath();
                            attachment.resourceUrl = persisted.resourceUrl();
                            attachment.thumbnailUrl = persisted.thumbnailUrl();
                            attachment.attachmentHash = persisted.hash();
                            // Image is now on disk — free the base64 string from the pipeline.
                            // Downstream (CLI) reads from localPath; display uses resourceUrl.
                            attachment.data = null;
                            LOG.debug(String.format(
                                    "[ClaudeImageDiag][SessionActionHandlers] persisted image att[%d]: localPath=%s, resourceUrl=%s, thumbnailUrl=%s, hash=%s",
                                    i, attachment.localPath, attachment.resourceUrl,
                                    attachment.thumbnailUrl, attachment.attachmentHash));
                        } else {
                            LOG.debug("[ClaudeImageDiag][SessionActionHandlers] image persistence returned null for att[" + i + "]: fileName=" + fileName + ", mediaType=" + mediaType);
                        }
                    } else if (mediaType.startsWith("image/")) {
                        LOG.debug("[ClaudeImageDiag][SessionActionHandlers] image attachment has no base64 data: att[" + i + "], fileName=" + fileName);
                    }
                    atts.add(attachment);
                }
            } else {
                LOG.debug("[ClaudeImageDiag][SessionActionHandlers] no attachments array in payload for send_message_with_attachments");
            }

            // [FIX] Extract agent prompt from the payload for per-tab agent selection
            String agentPrompt = null;
            String requestedPermissionMode = null;
            if (payload != null && payload.has("agent") && !payload.get("agent").isJsonNull()) {
                JsonObject agent = payload.getAsJsonObject("agent");
                if (agent.has("prompt") && !agent.get("prompt").isJsonNull()) {
                    agentPrompt = agent.get("prompt").getAsString();
                    String agentName = agent.has("name") ? agent.get("name").getAsString() : "Unknown";
                    LOG.info("[SessionActionHandlers] Using agent from attachment message: " + agentName);
                }
            }

            // [FIX] Extract file tags from the payload (for Codex context injection)
            List<String> fileTagPaths = null;
            if (payload != null && payload.has("fileTags") && payload.get("fileTags").isJsonArray()) {
                JsonArray fileTagsArray = payload.getAsJsonArray("fileTags");
                fileTagPaths = new ArrayList<>();
                for (int i = 0; i < fileTagsArray.size(); i++) {
                    JsonObject fileTag = fileTagsArray.get(i).getAsJsonObject();
                    if (fileTag.has("absolutePath") && !fileTag.get("absolutePath").isJsonNull()) {
                        fileTagPaths.add(fileTag.get("absolutePath").getAsString());
                    }
                }
                if (!fileTagPaths.isEmpty()) {
                    LOG.info("[SessionActionHandlers] Extracted " + fileTagPaths.size() + " file tags for attachment message");
                }
            }

            // Legacy compatibility only. Normal webview sends do not use permissionMode;
            // SessionSendService resolves session mode before requested mode.
            if (payload != null && payload.has("permissionMode") && !payload.get("permissionMode").isJsonNull()) {
                String mode = payload.get("permissionMode").getAsString();
                if (SessionState.isValidPermissionMode(mode)) {
                    requestedPermissionMode = mode;
                } else {
                    LOG.warn("[SessionActionHandlers] Ignoring invalid permissionMode from attachment payload: " + mode);
                }
            }

            sendMessageWithAttachments(text, atts, agentPrompt, fileTagPaths, requestedPermissionMode);
        } catch (Exception e) {
            LOG.error("[SessionActionHandlers] 解析附件负载失败: " + e.getMessage(), e);
            handleSendMessage(content);
        }
    }

    void handleInterruptSession() {
        context.getSession().interrupt().thenRun(() -> {
            ApplicationManager.getApplication().invokeLater(() -> {
                // [FIX] Notify frontend that stream has ended and reset loading state
                // This ensures streamActive flag is reset and loading=false takes effect
                context.callJavaScript("onStreamEnd");
                context.callJavaScript("showLoading", "false");
            });
        });
    }

    // --- steer(B1 mid-turn 注入) ---

    /**
     * steer_queued_message:把排队消息注入运行中的轮。payload {requestId, message};
     * 结算回执经 STEER_RESULT 下行(requestId 匹配):steered = 前端出队并落 transcript 行,
     * undelivered/rejected = 前端保留队列并提示。
     */
    void handleSteerQueuedMessage(JsonObject payload) {
        String requestId = payload != null && payload.has("requestId") && payload.get("requestId").isJsonPrimitive()
                ? payload.get("requestId").getAsString() : null;
        String message = payload != null && payload.has("message") && payload.get("message").isJsonPrimitive()
                ? payload.get("message").getAsString() : null;
        if (requestId == null || requestId.isBlank()) {
            LOG.warn("[Steer][SessionActionHandlers] missing requestId, dropped");
            return;
        }
        java.util.concurrent.CompletableFuture<com.github.claudecodegui.cli.SteerOutcome> future = null;
        try {
            ClaudeSession session = context.getSession();
            future = session != null ? session.steerQueued(message) : null;
        } catch (Exception e) {
            LOG.warn("[Steer][SessionActionHandlers] dispatch failed: " + e.getMessage(), e);
        }
        if (future == null) {
            dispatchSteerResult(requestId, "rejected", "no_active_turn");
            return;
        }
        future.whenComplete((outcome, error) -> {
            if (error != null) {
                dispatchSteerResult(requestId, "rejected", error.getMessage());
                return;
            }
            dispatchSteerResult(requestId,
                    outcome != null && outcome.delivered() ? "steered" : "undelivered",
                    outcome != null ? outcome.reason() : "error");
        });
    }

    /** steer 结算回执下行(STEER_RESULT,requestId 匹配)。 */
    private void dispatchSteerResult(String requestId, String status, String reason) {
        JsonObject payloadOut = new JsonObject();
        payloadOut.addProperty("requestId", requestId);
        payloadOut.addProperty("status", status);
        payloadOut.addProperty("reason", reason == null ? "" : reason);
        context.dispatchEvent(com.github.claudecodegui.protocol.DownstreamEvent.STEER_RESULT.value(),
                payloadOut.toString());
    }

    // --- /btw 侧问(独立 one-shot CLI 进程,不进主 transcript) ---

    void handleAskSideQuestion(JsonObject payload) {
        String requestId = payload != null && payload.has("requestId") && payload.get("requestId").isJsonPrimitive()
                ? payload.get("requestId").getAsString() : null;
        String question = payload != null && payload.has("question") && payload.get("question").isJsonPrimitive()
                ? payload.get("question").getAsString() : null;
        if (context.getSession() == null) {
            // 无活动会话也必答(校验失败在 service 内同样必答;这里先行短路防空跑)。
            sideQuestionService.cancel(requestId);
            sideQuestionError(requestId, "side_question_no_session");
            return;
        }
        sideQuestionService.ask(requestId, question);
    }

    void handleCancelSideQuestion(JsonObject payload) {
        String requestId = payload != null && payload.has("requestId") && payload.get("requestId").isJsonPrimitive()
                ? payload.get("requestId").getAsString() : null;
        sideQuestionService.cancel(requestId);
    }

    private void sideQuestionError(String requestId, String errorCode) {
        JsonObject payloadOut = new JsonObject();
        payloadOut.addProperty("requestId", requestId == null ? "" : requestId);
        payloadOut.addProperty("status", "error");
        payloadOut.addProperty("error", errorCode);
        context.dispatchEvent(com.github.claudecodegui.protocol.DownstreamEvent.SIDE_QUESTION_RESULT.value(),
                payloadOut.toString());
    }

    void handleRestartSession() {
        context.getSession().restart().thenRun(() -> {
            ApplicationManager.getApplication().invokeLater(() -> {});
        });
    }

    // --- Private helpers ---

    private void sendMessageWithAttachments(
        String prompt,
        List<ClaudeSession.Attachment> attachments,
        String agentPrompt,
        List<String> fileTagPaths,
        String requestedPermissionMode
    ) {
        final String finalAgentPrompt = agentPrompt;
        final List<String> finalFileTagPaths = fileTagPaths;
        final String finalRequestedPermissionMode = requestedPermissionMode;
        ClaudeSession currentSession = context.getSession();
        LOG.debug(String.format(
                "[CliConcurrencyDiag][SessionActionHandlers] accepted send_msg_atts: provider=%s, cliMode=%s, sid=%s, chId=%s, chars=%d, atts=%d, thread=%s",
                currentSession != null ? currentSession.getProvider() : context.getCurrentProvider(),
                isCliModeActive(),
                currentSession != null ? currentSession.getSessionId() : "(none)",
                currentSession != null ? currentSession.getChannelId() : "(none)",
                prompt.length(),
                attachments != null ? attachments.size() : 0,
                Thread.currentThread().getName()));

        CompletableFuture.runAsync(() -> {
            long dispatchStartNanos = System.nanoTime();
            String currentWorkingDir = determineWorkingDirectory();
            String previousCwd = context.getSession().getCwd();
            if (!currentWorkingDir.equals(previousCwd)) {
                context.getSession().setCwd(currentWorkingDir);
                LOG.info("[SessionActionHandlers] Updated working directory: " + currentWorkingDir);
            }

            // Capture project for use in async callbacks
            var project = context.getProject();
            if (project != null) {
                ClaudeNotifier.setWaiting(project);
            }

            // [FIX] Pass agent prompt and file tags directly to session
            LOG.info(String.format(
                    "[CliConcurrencyDiag][SessionActionHandlers] invoking session.send atts: provider=%s, cliMode=%s, sid=%s, chId=%s, elapsed=%dms, thread=%s",
                    context.getSession().getProvider(),
                    isCliModeActive(),
                    context.getSession().getSessionId(),
                    context.getSession().getChannelId(),
                    (System.nanoTime() - dispatchStartNanos) / 1_000_000,
                    Thread.currentThread().getName()));
            context.getSession().send(prompt, attachments, finalAgentPrompt, finalFileTagPaths,
                    finalRequestedPermissionMode)
                .thenRun(() -> {
                })
                .exceptionally(ex -> {
                    LOG.error("Failed to send message with attachments", ex);
                    ApplicationManager.getApplication().invokeLater(() -> {
                        context.callJavaScript("addErrorMessage", context.escapeJs("发送失败: " + ex.getMessage()));
                    });
                    return null;
                    });
        }, AppExecutorUtil.getAppExecutorService());
    }

    private boolean isCliModeActive() {
        try {
            ClaudeSession currentSession = context.getSession();
            String provider = currentSession != null ? currentSession.getProvider() : context.getCurrentProvider();
            // runtime 维度已消除(SDK 调用模式已移除,CLI 为唯一路径):
            // 等价的 enabled 检查——provider 有效且按路由策略启用即为 true。
            ProviderType providerType = ProviderType.fromString(provider);
            RuntimePolicyConfig policy = context.getSettingsService().getRuntimePolicy();
            RuntimePolicyConfig effectivePolicy = policy != null
                    ? policy.mergeWithDefaults()
                    : RuntimePolicyConfig.getDefault();
            ProviderRuntimePolicy providerPolicy = effectivePolicy.of(providerType);
            return providerPolicy != null && providerPolicy.enabled();
        } catch (Exception e) {
            // 解析失败(policy 缺失/禁用)默认非 CLI,避免 IllegalStateException 冒泡中断单次消息处理。
            LOG.warn("[Runtime] Failed to resolve CLI mode, defaulting to false: " + e.getMessage());
            return false;
        }
    }

    private String determineWorkingDirectory() {
        String projectPath = context.getProject().getBasePath();

        // Prefer the user-configured working directory first, normalized so that
        // relative segments (e.g. "..") are collapsed. This must match the directory
        // history is stored under (see WorkingDirectoryManager#resolveEffectiveWorkingDirectory).
        if (projectPath != null && new File(projectPath).exists()) {
            try {
                com.github.claudecodegui.settings.CodemossSettingsService settingsService =
                        new com.github.claudecodegui.settings.CodemossSettingsService();
                String customWorkingDir = settingsService.getCustomWorkingDirectory(projectPath);

                if (customWorkingDir != null && !customWorkingDir.isEmpty()) {
                    // Resolve relative paths against the project root.
                    File workingDirFile = new File(customWorkingDir);
                    if (!workingDirFile.isAbsolute()) {
                        workingDirFile = new File(projectPath, customWorkingDir);
                    }

                    // Validate that the directory exists.
                    if (workingDirFile.exists() && workingDirFile.isDirectory()) {
                        String resolvedPath = workingDirFile.getAbsolutePath();
                        LOG.info("[SessionActionHandlers] Using custom working directory: " + resolvedPath);
                        return resolvedPath;
                    } else {
                        LOG.warn("[SessionActionHandlers] Custom working directory does not exist: " + workingDirFile.getAbsolutePath() + ", falling back");
                    }
                }
            } catch (Exception e) {
                LOG.warn("[SessionActionHandlers] Failed to read custom working directory: " + e.getMessage());
            }
        }

        // When projectPath is invalid (null or missing), try the active file's
        // parent directory first — typical case: single-file temporary project
        // (projectPath in /tmp) while the actual file is under the user's home.
        if (projectPath == null || !new File(projectPath).exists()) {
            String activeFileDir = resolveWorkingDirectoryFromActiveFile(projectPath);
            if (activeFileDir != null && !activeFileDir.isEmpty()) {
                return activeFileDir;
            }
            String userHome = PlatformUtils.getHomeDirectory();
            LOG.warn("[SessionActionHandlers] Using user home directory as fallback: " + userHome);
            return userHome;
        }

        // Use project root as the default working directory.
        return projectPath;
    }

    private String resolveWorkingDirectoryFromActiveFile(String projectPath) {
        try {
            VirtualFile[] selectedFiles = ApplicationManager.getApplication().runReadAction(
                    (com.intellij.openapi.util.Computable<VirtualFile[]>) () ->
                            FileEditorManager.getInstance(context.getProject()).getSelectedFiles()
            );
            if (selectedFiles == null || selectedFiles.length == 0) {
                return null;
            }

            for (VirtualFile selectedFile : selectedFiles) {
                if (selectedFile == null || !selectedFile.isInLocalFileSystem()) {
                    continue;
                }

                String selectedPath = selectedFile.getPath();
                if (selectedPath == null || selectedPath.isEmpty()) {
                    continue;
                }

                File localFile = new File(selectedPath);
                if (!localFile.exists()) {
                    continue;
                }

                String filePath = localFile.getAbsolutePath();
                String candidateDir = localFile.isDirectory()
                        ? filePath
                        : localFile.getParent();
                if (candidateDir == null || candidateDir.isEmpty()) {
                    continue;
                }

                if (projectPath != null && !projectPath.isEmpty() && isPathWithin(filePath, projectPath)) {
                    continue;
                }

                LOG.info("[SessionActionHandlers] Active file is outside project root, using its parent as working directory: "
                        + candidateDir + " (activeFile=" + filePath + ", projectPath=" + projectPath + ")");
                return candidateDir;
            }
        } catch (Exception e) {
            LOG.debug("[SessionActionHandlers] Failed to resolve working directory from active file: " + e.getMessage());
        }

        return null;
    }

    private boolean isPathWithin(String childPath, String basePath) {
        if (childPath == null || basePath == null) {
            return false;
        }

        try {
            Path child = Paths.get(childPath).toAbsolutePath().normalize();
            Path base = Paths.get(basePath).toAbsolutePath().normalize();
            return child.startsWith(base);
        } catch (Exception ignored) {
            return childPath.startsWith(basePath);
        }
    }
}
