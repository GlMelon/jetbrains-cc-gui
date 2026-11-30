package com.github.claudecodegui.permission;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;

import javax.swing.*;
import java.nio.file.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.util.GsonHolder;

/**
 * Permission service - handles permission requests from the Node.js process
 */
public class PermissionService implements Disposable {

    private static final Logger LOG = Logger.getInstance(PermissionService.class);

    private final Project project;
    private final Path permissionDir;
    private final String sessionId;
    private final Gson gson = GsonHolder.GSON;
    private volatile long lastActivityTime = System.currentTimeMillis();
    private volatile PermissionDecisionListener decisionListener;

    private static final int DIALOG_SHOWER_POLL_INTERVAL_MS = 100;
    private static final int DIALOG_SHOWER_POLL_MAX_ATTEMPTS = 20;

    private final PermissionDecisionStore decisionStore;
    private final PermissionDialogRouter dialogRouter;
    private final PermissionFileProtocol fileProtocol;
    private final PermissionRequestWatcher requestWatcher;

    // Track request files currently being processed to avoid duplicate handling
    private final Set<String> processingRequests = ConcurrentHashMap.newKeySet();

    // stop() is reachable from tab dispose, project disposal hook, and lazy stale
    // cleanup; this guard makes it idempotent so double-stop is a no-op.
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private void debugLog(String tag, String message) {
        LOG.debug(String.format("[%s] %s", tag, message));
    }

    private void debugLog(String tag, String message, Object data) {
        LOG.debug(String.format("[%s] %s | Data: %s", tag, message, this.gson.toJson(data)));
    }

    // ── Enums & Inner Types ────────────────────────────────────────────

    public enum PermissionResponse {
        ALLOW(1, "Allow"),
        ALLOW_ALWAYS(2, "Allow and don't ask again"),
        DENY(3, "Deny");

        private final int value;
        private final String description;

        PermissionResponse(int value, String description) {
            this.value = value;
            this.description = description;
        }

        public int getValue() { return value; }
        public String getDescription() { return description; }

        public static PermissionResponse fromValue(int value) {
            for (PermissionResponse response : values()) {
                if (response.value == value) { return response; }
            }
            return null;
        }

        public boolean isAllow() { return this == ALLOW || this == ALLOW_ALWAYS; }
    }

    public static class PermissionDecision {
        private final String toolName;
        private final JsonObject inputs;
        private final PermissionResponse response;

        public PermissionDecision(String toolName, JsonObject inputs, PermissionResponse response) {
            this.toolName = toolName;
            this.inputs = inputs;
            this.response = response;
        }

        public String getToolName() { return toolName; }
        public JsonObject getInputs() { return inputs; }
        public PermissionResponse getResponse() { return response; }

    }

    public interface PermissionDecisionListener {
        void onDecision(PermissionDecision decision);
    }

    public interface PermissionDialogShower {
        CompletableFuture<Integer> showPermissionDialog(String toolName, JsonObject inputs);
    }

    public interface AskUserQuestionDialogShower {
        CompletableFuture<JsonObject> showAskUserQuestionDialog(String requestId, JsonObject questions);
    }

    public interface PlanApprovalDialogShower {
        CompletableFuture<JsonObject> showPlanApprovalDialog(String requestId, JsonObject planData);
    }

    // ── Constructor & Factory Methods ──────────────────────────────────

    private PermissionService(Project project, String sessionId) {
        this.project = project;
        this.sessionId = sessionId;

        String envDir = System.getenv("CLAUDE_PERMISSION_DIR");
        if (envDir != null && !envDir.trim().isEmpty()) {
            this.permissionDir = Paths.get(envDir);
            debugLog("INIT", "Using permission dir from env CLAUDE_PERMISSION_DIR: " + envDir);
        } else {
            this.permissionDir = Paths.get(System.getProperty("java.io.tmpdir"), "claude-permission");
            debugLog("INIT", "Env CLAUDE_PERMISSION_DIR not set, using tmp dir: " + this.permissionDir);
        }
        debugLog("INIT", "Session ID: " + this.sessionId);
        try {
            Files.createDirectories(permissionDir);
            debugLog("INIT", "Permission directory created/verified: " + permissionDir);
        } catch (java.io.IOException e) {
            debugLog("INIT_ERROR", "Failed to create permission dir: " + e.getMessage());
            LOG.error("Error occurred", e);
        }

        this.decisionStore = new PermissionDecisionStore();
        this.dialogRouter = new PermissionDialogRouter((tag, message) -> debugLog(tag, message));
        this.fileProtocol = new PermissionFileProtocol(permissionDir, sessionId, gson, (tag, message) -> debugLog(tag, message));
        this.requestWatcher = new PermissionRequestWatcher(
                permissionDir, sessionId, fileProtocol, (tag, message) -> debugLog(tag, message));

        registerProjectDisposalHook(project);
    }

    /**
     * Proactively evict this service from PermissionSessionRegistry when its project is
     * disposed, so a skipped tab dispose cannot pin a dead Project (and the watcher
     * thread) in the static registry map until the 24h lazy cleanup fires.
     */
    private void registerProjectDisposalHook(Project project) {
        if (project == null || project.isDisposed()) {
            return;
        }
        try {
            Disposer.register(project, (Disposable) () -> PermissionSessionRegistry.evict(this));
        } catch (Exception e) {
            LOG.warn("Failed to register project disposal hook for permission session "
                    + sessionId + ": " + e.getMessage());
        }
    }

    public String getSessionId() { return this.sessionId; }

    public static synchronized PermissionService getInstance(Project project, String sessionId) {
        return PermissionSessionRegistry.getInstance(
                sessionId,
                () -> new PermissionService(project, PermissionSessionRegistry.newLegacySessionId()),
                sid -> new PermissionService(project, sid));
    }

    public static synchronized void removeInstance(String sessionId) {
        PermissionSessionRegistry.removeInstance(sessionId);
    }

    // ── Public API ─────────────────────────────────────────────────────

    public void registerDialogShower(Project project, PermissionDialogShower shower) {
        dialogRouter.registerPermissionDialogShower(project, shower);
    }

    public void unregisterDialogShower(Project project) {
        dialogRouter.unregisterPermissionDialogShower(project);
    }

    public void registerAskUserQuestionDialogShower(Project project, AskUserQuestionDialogShower shower) {
        dialogRouter.registerAskUserQuestionDialogShower(project, shower);
    }

    public void unregisterAskUserQuestionDialogShower(Project project) {
        dialogRouter.unregisterAskUserQuestionDialogShower(project);
    }

    public void registerPlanApprovalDialogShower(Project project, PlanApprovalDialogShower shower) {
        dialogRouter.registerPlanApprovalDialogShower(project, shower);
    }

    public void unregisterPlanApprovalDialogShower(Project project) {
        dialogRouter.unregisterPlanApprovalDialogShower(project);
    }

    public void clearDecisionMemory() {
        int paramSize = decisionStore.getParameterMemorySize();
        int toolSize = decisionStore.getToolMemorySize();
        decisionStore.clear();
        debugLog("MEMORY_CLEAR", "Cleared: param=" + paramSize + ", tool=" + toolSize + ", session=" + sessionId);
    }

    public void start() {
        this.lastActivityTime = System.currentTimeMillis();
        requestWatcher.start(new PermissionRequestWatcher.RequestHandler() {
            @Override
            public void handlePermissionRequest(Path requestFile) {
                PermissionService.this.handlePermissionRequest(requestFile);
            }

            @Override
            public void handleAskUserQuestionRequest(Path requestFile) {
                PermissionService.this.handleAskUserQuestionRequest(requestFile);
            }

            @Override
            public void handlePlanApprovalRequest(Path requestFile) {
                PermissionService.this.handlePlanApprovalRequest(requestFile);
            }
        });
    }

    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        requestWatcher.stop();
        fileProtocol.cleanupSessionFiles();
        processingRequests.clear();
        decisionStore.clear();
        decisionListener = null;
        LOG.info("PermissionService stopped and resources cleaned up for session: " + sessionId);
    }

    @Override
    public void dispose() {
        stop();
    }

    long getLastActivityTime() {
        return lastActivityTime;
    }

    // ── Common Helpers ─────────────────────────────────────────────────

    /**
     * Acquire exclusive processing of a request file and read its content.
     * Handles deduplication, file readiness wait, and content reading.
     *
     * @return the file content, or null if the file should be skipped
     */
    private String acquireRequestContent(Path requestFile, String logTag) {
        String fileName = requestFile.getFileName().toString();
        if (!processingRequests.add(fileName)) {
            debugLog(logTag, "Already being processed, skipping: " + fileName);
            return null;
        }
        if (!fileProtocol.waitForFileReady(requestFile)) {
            debugLog(logTag, "File not ready: " + fileName);
            processingRequests.remove(fileName);
            return null;
        }
        try {
            return Files.readString(requestFile);
        } catch (NoSuchFileException e) {
            debugLog(logTag, "File missing while reading: " + fileName);
            processingRequests.remove(fileName);
            return null;
        } catch (java.io.IOException e) {
            debugLog(logTag, "Error reading file: " + e.getMessage());
            LOG.error("Error occurred", e);
            processingRequests.remove(fileName);
            return null;
        }
    }

    private void safeDeleteFile(Path file, String logTag) {
        try {
            Files.deleteIfExists(file);
            debugLog(logTag, "Deleted: " + file.getFileName());
        } catch (Exception e) {
            debugLog(logTag, "Failed to delete: " + e.getMessage());
        }
    }

    /**
     * Resolve a PermissionResponse from an integer value, defaulting to DENY.
     */
    private PermissionResponse resolveDecision(int responseValue) {
        PermissionResponse decision = PermissionResponse.fromValue(responseValue);
        if (decision == null) {
            LOG.warn("Response value " + responseValue + " mapped to null, defaulting to DENY");
            return PermissionResponse.DENY;
        }
        return decision;
    }

    private void notifyDecision(String toolName, JsonObject inputs, PermissionResponse response) {
        PermissionDecisionListener listener = this.decisionListener;
        if (listener == null || response == null) {
            return;
        }
        try {
            listener.onDecision(new PermissionDecision(toolName, inputs, response));
        } catch (Exception e) {
            LOG.error("Error occurred", e);
        }
    }

    // ── Permission Request Handling ────────────────────────────────────

    /**
     * 进程内 AskUserQuestion 请求入口(codex app-server 异步问题等不经文件协议的信道,
     * 对称 {@link #requestInteractivePermission})。
     *
     * <p>按 cwd 路由到前端 AskUserQuestion 对话框(复用 {@code dialog.ask_user_question}
     * 事件与 {@code ask_user_question_response} 回传,通知 toast 等前端行为随之复用);
     * 无可用 shower / 任何异常 → 空应答(调用方按「用户关闭」语义兜底,保守不致命)。
     * 应答以问题文本为键(前端 {@code Record<questionText, string | string[]>}),空对象 = 关闭。</p>
     *
     * @param requestId 请求唯一 id(前端回传路由 key)
     * @param questions 归一化问题数组(见 CodexAsyncQuestions.normalizeQuestions 的对话框形状)
     * @param cwd       请求来源工作目录(多项目对话框路由;可为 null)
     * @return 应答对象;空对象表示用户关闭(不会为 null,不会异常完成)
     */
    public CompletableFuture<JsonObject> requestInteractiveAskUserQuestion(
            String requestId, JsonArray questions, String cwd) {
        this.lastActivityTime = System.currentTimeMillis();
        JsonObject payload = new JsonObject();
        payload.addProperty("requestId", requestId);
        payload.add("questions", questions == null ? new JsonArray() : questions);
        try {
            JsonObject routingRequest = new JsonObject();
            if (cwd != null && !cwd.isEmpty()) {
                routingRequest.addProperty("cwd", cwd);
            }
            AskUserQuestionDialogShower shower =
                    dialogRouter.findAskUserQuestionDialogShower(routingRequest);
            if (shower == null) {
                debugLog("ASK_INPROC_NO_DIALOG", "No in-process dialog shower, answering dismissed for: " + requestId);
                return CompletableFuture.completedFuture(new JsonObject());
            }
            return shower.showAskUserQuestionDialog(requestId, payload)
                    .thenApply(answers -> answers == null ? new JsonObject() : answers)
                    .exceptionally(ex -> {
                        LOG.warn("[ASK_INPROC] dialog failed, answering dismissed: " + ex.getMessage());
                        return new JsonObject();
                    });
        } catch (Exception e) {
            LOG.error("[ASK_INPROC] Error: " + e.getMessage(), e);
            return CompletableFuture.completedFuture(new JsonObject());
        }
    }

    /**
     * 进程内权限请求入口(opencode serve 等不经文件协议的信道)。
     *
     * <p>语义与 {@link #handlePermissionRequest} 对齐:工具级 / 参数级决策记忆命中直接返回,
     * 否则按 cwd 路由到前端权限对话框;无可用 shower 时回退系统对话框(对齐文件流兜底)。
     * 任何异常 / 超时 / 空响应一律 DENY(保守)。决策经 {@link #notifyDecision} 广播,
     * ALLOW_ALWAYS 按 SEC-02 规则写入记忆(命令执行类工具按参数记忆,其余按工具记忆)。</p>
     *
     * @param toolName 工具名(用于记忆匹配与对话框展示)
     * @param inputs   工具输入(对话框展示与参数级记忆 key)
     * @param cwd      请求来源工作目录(多项目对话框路由;可为 null)
     * @return 用户 / 记忆 / 兜底的最终决策
     */
    public CompletableFuture<PermissionResponse> requestInteractivePermission(
            String toolName, JsonObject inputs, String cwd) {
        this.lastActivityTime = System.currentTimeMillis();
        try {
            PermissionResponse toolDecision = decisionStore.getToolDecision(toolName);
            if (toolDecision != null) {
                debugLog("MEMORY_HIT", "Tool-level (in-process): " + toolName + " -> " + toolDecision);
                notifyDecision(toolName, inputs, toolDecision);
                return CompletableFuture.completedFuture(toolDecision);
            }
            PermissionResponse remembered = decisionStore.getParameterDecision(toolName, inputs);
            if (remembered != null) {
                debugLog("PARAM_MEMORY_HIT", "(in-process) " + toolName + " -> " + remembered);
                notifyDecision(toolName, inputs, remembered);
                return CompletableFuture.completedFuture(remembered);
            }

            JsonObject routingRequest = new JsonObject();
            if (cwd != null && !cwd.isEmpty()) {
                routingRequest.addProperty("cwd", cwd);
            }
            PermissionDialogShower shower = dialogRouter.findPermissionDialogShower(routingRequest, "MATCH_INPROC_PROJECT");
            if (shower == null) {
                debugLog("FALLBACK_DIALOG", "In-process request using JOptionPane for: " + toolName);
                return systemDialogDecision(toolName, inputs);
            }

            CompletableFuture<PermissionResponse> result = new CompletableFuture<>();
            shower.showPermissionDialog(toolName, inputs).whenComplete((response, error) -> {
                PermissionResponse decision = error != null
                        ? PermissionResponse.DENY : resolveDecision(response);
                rememberAlwaysDecision(toolName, inputs, decision);
                notifyDecision(toolName, inputs, decision);
                result.complete(decision);
            });
            return result;
        } catch (Exception e) {
            LOG.error("[PERM_INPROC] Error: " + e.getMessage(), e);
            return CompletableFuture.completedFuture(PermissionResponse.DENY);
        }
    }

    /**
     * ALLOW_ALWAYS 决策写入记忆(SEC-02):命令执行类工具(Bash/Agent)按 command 串记忆,
     * 其余工具(Edit/Write 等)按 tool-level 记忆。
     */
    private void rememberAlwaysDecision(String toolName, JsonObject inputs, PermissionResponse decision) {
        if (decision != PermissionResponse.ALLOW_ALWAYS) {
            return;
        }
        if (PermissionDecisionStore.isCommandExecutionTool(toolName)) {
            decisionStore.rememberParameterDecision(toolName, inputs, PermissionResponse.ALLOW_ALWAYS);
        } else {
            decisionStore.rememberToolDecision(toolName, PermissionResponse.ALLOW_ALWAYS);
        }
    }

    /** 系统对话框兜底(无前端 shower 时),30s 超时对齐文件流 dispatchPermissionFallback。 */
    private CompletableFuture<PermissionResponse> systemDialogDecision(String toolName, JsonObject inputs) {
        CompletableFuture<Integer> future = new CompletableFuture<>();
        ApplicationManager.getApplication().invokeLater(
                () -> future.complete(showSystemPermissionDialog(toolName, inputs)));
        return future.orTimeout(30, TimeUnit.SECONDS)
                .thenApply(this::resolveDecision)
                .exceptionally(ex -> PermissionResponse.DENY);
    }

    /** Pull the per-request secret token Node embedded in the request, if present. */
    private static String extractRequestToken(JsonObject request) {
        if (request != null && request.has("requestToken") && !request.get("requestToken").isJsonNull()) {
            return request.get("requestToken").getAsString();
        }
        return null;
    }

    private void handlePermissionRequest(Path requestFile) {
        String fileName = requestFile.getFileName().toString();
        long startTime = System.currentTimeMillis();
        this.lastActivityTime = startTime;

        String content = acquireRequestContent(requestFile, "PERM");
        if (content == null) { return; }

        try {
            JsonObject request = gson.fromJson(content, JsonObject.class);
            String requestId = request.get("requestId").getAsString();
            fileProtocol.registerRequestToken(requestId, extractRequestToken(request));
            String toolName = request.get("toolName").getAsString();
            JsonObject inputs = request.get("inputs").getAsJsonObject();

            // Check tool-level permission memory
            PermissionResponse toolDecision = decisionStore.getToolDecision(toolName);
            if (toolDecision != null) {
                boolean allow = toolDecision.isAllow();
                debugLog("MEMORY_HIT", "Tool-level: " + toolName + " -> " + (allow ? "ALLOW" : "DENY"));
                fileProtocol.writePermissionResponse(requestId, allow);
                notifyDecision(toolName, inputs, toolDecision);
                safeDeleteFile(requestFile, "PERM");
                return;
            }

            // Diff review for file-modifying tools (Edit, Write)
            if (DiffReviewService.isFileModifyingTool(toolName)
                    && tryDiffReview(request, requestFile, fileName, requestId, toolName, inputs)) {
                return;
            }

            // Check parameter-level permission memory
            PermissionResponse remembered = decisionStore.getParameterDecision(toolName, inputs);
            if (remembered != null) {
                boolean allow = remembered != PermissionResponse.DENY;
                debugLog("PARAM_MEMORY_HIT", toolName + " -> " + (allow ? "ALLOW" : "DENY"));
                fileProtocol.writePermissionResponse(requestId, allow);
                notifyDecision(toolName, inputs, remembered);
                safeDeleteFile(requestFile, "PERM");
                return;
            }

            // Route to frontend dialog or system dialog fallback
            PermissionDialogShower shower = dialogRouter.findPermissionDialogShower(request, "MATCH_PROJECT");
            if (shower != null) {
                safeDeleteFile(requestFile, "PERM");
                dispatchPermissionDialog(shower, requestId, toolName, inputs, fileName);
            } else {
                dispatchPermissionFallback(requestId, toolName, inputs, requestFile, fileName);
            }
        } catch (Exception e) {
            debugLog("HANDLE_ERROR", "Error handling request: " + e.getMessage());
            LOG.error("Error occurred", e);
        } finally {
            processingRequests.remove(fileName);
        }
    }

    private void dispatchPermissionDialog(PermissionDialogShower shower, String requestId,
                                          String toolName, JsonObject inputs, String fileName) {
        processingRequests.add(fileName); // re-add: caller's finally will remove, but async needs it
        final long dialogStart = System.currentTimeMillis();

        CompletableFuture<Integer> future = shower.showPermissionDialog(toolName, inputs);
        future.thenAccept(response -> {
            LOG.info("[PERM_FUTURE] response=" + response + ", elapsed="
                    + (System.currentTimeMillis() - dialogStart) + "ms, tool=" + toolName);
            try {
                PermissionResponse decision = resolveDecision(response);
                boolean allow = decision.isAllow();
                rememberAlwaysDecision(toolName, inputs, decision);
                notifyDecision(toolName, inputs, decision);
                fileProtocol.writePermissionResponse(requestId, allow);
            } catch (Exception e) {
                LOG.error("[PERM_FUTURE] Error: " + e.getMessage(), e);
            } finally {
                processingRequests.remove(fileName);
            }
        }).exceptionally(ex -> {
            LOG.error("[PERM_FUTURE] Exception: " + ex.getMessage(), ex);
            fileProtocol.writePermissionResponse(requestId, false);
            notifyDecision(toolName, inputs, PermissionResponse.DENY);
            processingRequests.remove(fileName);
            return null;
        });
    }

    private void dispatchPermissionFallback(String requestId, String toolName,
                                            JsonObject inputs, Path requestFile, String fileName) {
        debugLog("FALLBACK_DIALOG", "Using JOptionPane for: " + toolName);
        try {
            CompletableFuture<Integer> future = new CompletableFuture<>();
            ApplicationManager.getApplication().invokeLater(
                    () -> future.complete(showSystemPermissionDialog(toolName, inputs)));

            int response = future.get(30, TimeUnit.SECONDS);
            PermissionResponse decision = resolveDecision(response);
            boolean allow = decision.isAllow();
            if (decision == PermissionResponse.ALLOW_ALWAYS) {
                decisionStore.rememberParameterDecision(toolName, inputs, PermissionResponse.ALLOW_ALWAYS);
            }
            notifyDecision(toolName, inputs, decision);
            fileProtocol.writePermissionResponse(requestId, allow);
            Files.delete(requestFile);
        } catch (Exception e) {
            debugLog("FALLBACK_ERROR", "Error: " + e.getMessage());
            LOG.error("Error occurred", e);
        }
    }

    private int showSystemPermissionDialog(String toolName, JsonObject inputs) {
        StringBuilder message = new StringBuilder();
        message.append("Claude requests to perform the following action:\n\n");
        message.append("Tool: ").append(toolName).append("\n");
        if (inputs.has("file_path")) {
            message.append("File: ").append(inputs.get("file_path").getAsString()).append("\n");
        }
        if (inputs.has("command")) {
            message.append("Command: ").append(inputs.get("command").getAsString()).append("\n");
        }
        message.append("\nAllow this action?");

        Object[] options = {"Allow", "Deny"};
        int result = JOptionPane.showOptionDialog(null, message.toString(),
                "Permission Request - " + toolName, JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        return result == 0 ? PermissionResponse.ALLOW.getValue() : PermissionResponse.DENY.getValue();
    }

    // ── AskUserQuestion Request Handling ───────────────────────────────

    private void handleAskUserQuestionRequest(Path requestFile) {
        String fileName = requestFile.getFileName().toString();

        String content = acquireRequestContent(requestFile, "ASK");
        if (content == null) { return; }

        // Delete immediately to prevent duplicate polling (polling interval is 500ms)
        safeDeleteFile(requestFile, "ASK");

        JsonObject request;
        try {
            request = gson.fromJson(content, JsonObject.class);
        } catch (Exception e) {
            debugLog("ASK_PARSE_ERROR", "Failed to parse JSON: " + fileName);
            processingRequests.remove(fileName);
            return;
        }

        if (!request.has("requestId") || request.get("requestId").isJsonNull()
                || !request.has("toolName") || request.get("toolName").isJsonNull()) {
            debugLog("ASK_INVALID", "Missing required fields: " + fileName);
            processingRequests.remove(fileName);
            return;
        }

        String requestId = request.get("requestId").getAsString();
        fileProtocol.registerRequestToken(requestId, extractRequestToken(request));
        AskUserQuestionDialogShower shower = dialogRouter.findAskUserQuestionDialogShower(request);

        if (shower != null) {
            dispatchAskQuestionDialog(shower, requestId, request, fileName);
        } else {
            debugLog("ASK_NO_DIALOG", "No dialog shower, denying");
            fileProtocol.writeAskUserQuestionResponse(requestId, new JsonObject());
            processingRequests.remove(fileName);
        }
    }

    private void dispatchAskQuestionDialog(AskUserQuestionDialogShower shower,
                                           String requestId, JsonObject questionsData, String fileName) {
        final long dialogStart = System.currentTimeMillis();
        CompletableFuture<JsonObject> future = shower.showAskUserQuestionDialog(requestId, questionsData);

        future.thenAccept(answers -> {
            debugLog("ASK_RESPONSE", "Got answers after " + (System.currentTimeMillis() - dialogStart) + "ms");
            try {
                fileProtocol.writeAskUserQuestionResponse(requestId, answers);
            } catch (Exception e) {
                LOG.error("Error occurred", e);
            } finally {
                processingRequests.remove(fileName);
            }
        }).exceptionally(ex -> {
            debugLog("ASK_EXCEPTION", "Dialog exception: " + ex.getMessage());
            fileProtocol.writeAskUserQuestionResponse(requestId, new JsonObject());
            processingRequests.remove(fileName);
            return null;
        });
    }

    // ── PlanApproval Request Handling ──────────────────────────────────

    private void handlePlanApprovalRequest(Path requestFile) {
        String fileName = requestFile.getFileName().toString();

        String content = acquireRequestContent(requestFile, "PLAN");
        if (content == null) { return; }

        try {
            JsonObject request = gson.fromJson(content, JsonObject.class);
            String requestId = request.get("requestId").getAsString();
            fileProtocol.registerRequestToken(requestId, extractRequestToken(request));

            // Delete immediately to prevent duplicate processing
            safeDeleteFile(requestFile, "PLAN");

            PlanApprovalDialogShower shower = dialogRouter.findPlanApprovalDialogShower(request);
            if (shower != null) {
                dispatchPlanApprovalDialog(shower, requestId, request, fileName);
            } else {
                debugLog("PLAN_NO_DIALOG", "No dialog shower, denying");
                fileProtocol.writePlanApprovalResponse(requestId, false, CommonConstants.PERMISSION_MODE_DEFAULT);
                processingRequests.remove(fileName);
            }
        } catch (Exception e) {
            debugLog("PLAN_ERROR", "Error: " + e.getMessage());
            LOG.error("Error occurred", e);
            processingRequests.remove(fileName);
        }
    }

    private void dispatchPlanApprovalDialog(PlanApprovalDialogShower shower,
                                            String requestId, JsonObject request, String fileName) {
        final long dialogStart = System.currentTimeMillis();
        CompletableFuture<JsonObject> future = shower.showPlanApprovalDialog(requestId, request);

        future.thenAccept(response -> {
            debugLog("PLAN_RESPONSE", "Got response after " + (System.currentTimeMillis() - dialogStart) + "ms");
            try {
                boolean approved = response.has("approved") && response.get("approved").getAsBoolean();
                String targetMode = response.has("targetMode") ? response.get("targetMode").getAsString() : CommonConstants.PERMISSION_MODE_DEFAULT;
                fileProtocol.writePlanApprovalResponse(requestId, approved, targetMode);
            } catch (Exception e) {
                LOG.error("Error occurred", e);
                fileProtocol.writePlanApprovalResponse(requestId, false, CommonConstants.PERMISSION_MODE_DEFAULT);
            } finally {
                processingRequests.remove(fileName);
            }
        }).exceptionally(ex -> {
            debugLog("PLAN_EXCEPTION", "Dialog exception: " + ex.getMessage());
            fileProtocol.writePlanApprovalResponse(requestId, false, CommonConstants.PERMISSION_MODE_DEFAULT);
            processingRequests.remove(fileName);
            return null;
        });
    }

    // ── Diff Review ────────────────────────────────────────────────────

    private boolean tryDiffReview(JsonObject request, Path requestFile, String fileName,
                                  String requestId, String toolName, JsonObject inputs) {
        LOG.info("[DIFF_REVIEW] File-modifying tool: " + toolName
                + ", showers=" + dialogRouter.getPermissionDialogCount());

        Project matched = waitForDialogRegistration(request);
        if (matched == null) {
            return false;
        }

        CompletableFuture<DiffReviewResult> reviewFuture =
                DiffReviewService.reviewFileChange(matched, toolName, inputs);
        if (reviewFuture == null) {
            LOG.info("[DIFF_REVIEW] Not available for " + toolName + ", falling back");
            return false;
        }

        safeDeleteFile(requestFile, "DIFF_REVIEW");
        reviewFuture.thenAccept(result -> {
            handleDiffReviewResult(result, requestId, toolName, inputs);
            processingRequests.remove(fileName);
        }).exceptionally(ex -> {
            LOG.error("Diff review failed", ex);
            fileProtocol.writePermissionResponse(requestId, false);
            notifyDecision(toolName, inputs, PermissionResponse.DENY);
            processingRequests.remove(fileName);
            return null;
        });

        return true;
    }

    private Project waitForDialogRegistration(JsonObject request) {
        Project matched = dialogRouter.findProjectByCwd(request);
        if (matched != null || dialogRouter.getPermissionDialogCount() > 0) {
            return matched;
        }

        long maxWaitMs = (long) DIALOG_SHOWER_POLL_INTERVAL_MS * DIALOG_SHOWER_POLL_MAX_ATTEMPTS;
        LOG.info("[DIFF_REVIEW] Waiting for dialog registration (max " + maxWaitMs + "ms)...");
        int waited = 0;
        try {
            for (int i = 0; i < DIALOG_SHOWER_POLL_MAX_ATTEMPTS
                    && dialogRouter.getPermissionDialogCount() == 0; i++) {
                Thread.sleep(DIALOG_SHOWER_POLL_INTERVAL_MS);
                waited += DIALOG_SHOWER_POLL_INTERVAL_MS;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        matched = dialogRouter.findProjectByCwd(request);
        LOG.info("[DIFF_REVIEW] Retry after " + waited + "ms: "
                + (matched != null ? matched.getName() : "null"));
        return matched;
    }

    private void handleDiffReviewResult(DiffReviewResult result, String requestId,
                                        String toolName, JsonObject inputs) {
        try {
            if (result.isAccepted()) {
                if (result.isAlwaysAllow()) {
                    decisionStore.rememberToolDecision(toolName, PermissionResponse.ALLOW_ALWAYS);
                }
                fileProtocol.writePermissionResponse(requestId, true);
                notifyDecision(toolName, inputs,
                        result.isAlwaysAllow() ? PermissionResponse.ALLOW_ALWAYS : PermissionResponse.ALLOW);
            } else {
                fileProtocol.writePermissionResponse(requestId, false);
                notifyDecision(toolName, inputs, PermissionResponse.DENY);
            }
        } catch (Exception e) {
            LOG.error("Error processing diff review result", e);
            fileProtocol.writePermissionResponse(requestId, false);
            notifyDecision(toolName, inputs, PermissionResponse.DENY);
        }
    }
}
