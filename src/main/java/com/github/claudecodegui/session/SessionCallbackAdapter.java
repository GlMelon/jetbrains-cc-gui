package com.github.claudecodegui.session;

import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.util.GsonHolder;
import com.github.claudecodegui.util.JsUtils;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.util.Alarm;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Named implementation of ClaudeSession.SessionCallback.
 * Replaces the large anonymous inner class in setupSessionCallbacks().
 * Delegates streaming events to StreamMessageCoalescer and UI events to JavaScript callbacks.
 */
public class SessionCallbackAdapter implements ClaudeSession.SessionCallback {

    private static final Logger LOG = Logger.getInstance(SessionCallbackAdapter.class);
    /** Throttle interval targeting ~30fps to balance responsiveness with UI thread load. */
    private static final int DELTA_THROTTLE_MS = 33;
    private static final int STREAM_END_FALLBACK_DELAY_MS = 5_000;

    /**
     * Callback interface for JavaScript calls from session events.
     */
    public interface JsTarget {
        void callJavaScript(String functionName, String... args);

        /**
         * 下行总线语义化入口,session 域唯一直接调用 callJavaScript 的合法出口。
         * 转义契约与 {@code HandlerContext.JsCallback#dispatchEvent}
         * 一致:payload 必须是未转义的原始字符串,由本出口统一 escapeJs;调用方禁止
         * 再手动转义(双转义会损坏 payload)。
         */
        default void dispatchEvent(String type, String payloadJson) {
            callJavaScript("window.__bridge.dispatch", type,
                    JsUtils.escapeJs(payloadJson == null ? "" : payloadJson));
        }

        /**
         * 后端回复活动的观察入口:渲染器隐藏/断连时仍未读,供 tab 未读红点使用
         * (见 {@code ChatWindowDelegate#onAssistantActivity})。默认空实现,不关心
         * 未读的 JsTarget 无需覆写。
         */
        default void onAssistantActivity() { }
    }

    private final StreamMessageCoalescer streamCoalescer;
    private final JsTarget jsTarget;
    private final BooleanSupplier slashCommandsFetchedSupplier;
    private final Runnable streamEndCallback;
    private final StreamDeltaThrottler contentDeltaThrottler;
    private final StreamDeltaThrottler thinkingDeltaThrottler;
    /**
     * 统一推送层开关:让"流式输出"与"思考区"两 toggle 对所有 provider 生效。
     * 流式 off → content delta 进 per-turn buffer,turn/段边界一次性 flush 全量;
     * 思考区 off → 丢弃 thinking delta 与 thinking-status(模型照常思考,只控显示)。
     * 纯逻辑组件,单测见 {@link TurnPushGateTest}。
     */
    private final TurnPushGate turnPushGate;
    private final Alarm streamEndFallbackAlarm;
    /** 本轮是否观察到 assistant 内容(delta 或收尾 flush);onStreamStart 复位。 */
    private volatile boolean assistantActivityObserved;
    private volatile boolean active = true;
    private volatile String responseStatusProviderLabel = null;
    private volatile long responseStatusTurnStartedAtMillis = 0L;
    /** 最近下发的 phase value,用于 onResponsePhase 同 phase 连续去重(防 CLI/SessionSend 双路重复下发闪烁)。 */
    private volatile String lastSentResponsePhase = null;
    private volatile boolean thinkingPhaseSent = false;
    private volatile boolean respondingPhaseSent = false;
    private volatile boolean toolingPhaseSent = false;
    private final AtomicBoolean streamEndStarted = new AtomicBoolean();
    private final AtomicBoolean streamEndSignalSent = new AtomicBoolean();
    /**
     * 单调递增的"流轮次"令牌。onStreamStart 递增,onStreamEnd 的双路径(primary flush 回调 +
     * Alarm 回退)都捕获并校验当前令牌。当上一轮的 flush 回调因慢速 JCEF IPC 延迟到
     * 本轮才执行时,令牌不匹配使其被丢弃,避免用上一轮的 stale sequence 向前端误发 streamEnd
     * (会提前结束本轮正在进行的流)。
     */
    private final AtomicLong streamGeneration = new AtomicLong();
    private final AtomicReference<String> lastSessionId = new AtomicReference<>();

    public SessionCallbackAdapter(
            StreamMessageCoalescer streamCoalescer,
            JsTarget jsTarget,
            BooleanSupplier slashCommandsFetchedSupplier,
            Runnable streamEndCallback,
            BooleanSupplier streamingEnabledSupplier,
            BooleanSupplier showThinkingEnabledSupplier
    ) {
        this.streamCoalescer = streamCoalescer;
        this.jsTarget = jsTarget;
        this.slashCommandsFetchedSupplier = slashCommandsFetchedSupplier;
        this.streamEndCallback = streamEndCallback;
        this.contentDeltaThrottler = new StreamDeltaThrottler(
                DELTA_THROTTLE_MS,
                delta -> {
                    if (!isInactive()) {
                        jsTarget.callJavaScript("onContentDelta", JsUtils.escapeJs(delta));
                    }
                }
        );
        this.thinkingDeltaThrottler = new StreamDeltaThrottler(
                DELTA_THROTTLE_MS,
                delta -> {
                    if (!isInactive()) {
                        jsTarget.callJavaScript("onThinkingDelta", JsUtils.escapeJs(delta));
                    }
                }
        );
        // 统一推送层开关:流式 off 时 content delta 由 gate 缓冲到 turn 边界一次性推送
        // (contentSink 直接 callJavaScript,不经 throttler——全量无需再节流);
        // 思考区 off 时 gate 在 notifyThinkingDelta/notifyThinkingStatusChanged 处丢弃。
        // 开关值在每个 turn 开始(onStreamStart)由 gate.onTurnStart 快照读取一次。
        this.turnPushGate = new TurnPushGate(
                delta -> {
                    if (!isInactive()) {
                        jsTarget.callJavaScript("onContentDelta", JsUtils.escapeJs(delta));
                    }
                },
                streamingEnabledSupplier,
                showThinkingEnabledSupplier
        );
        this.streamEndFallbackAlarm = new Alarm(Alarm.ThreadToUse.SWING_THREAD);
    }

    public void deactivate() {
        active = false;
        contentDeltaThrottler.dispose();
        thinkingDeltaThrottler.dispose();
        streamEndFallbackAlarm.cancelAllRequests();
    }

    private boolean isInactive() {
        return !active;
    }

    @Override
    public void onMessageUpdate(List<ClaudeSession.Message> messages) {
        if (isInactive()) {
            return;
        }
        streamCoalescer.enqueue(messages);
    }

    @Override
    public void onStateChange(boolean busy, boolean loading, String error) {
        if (isInactive()) {
            return;
        }
        // The webview queue owns JS-thread marshalling; only the VFS refresh needs the EDT.
        if (!loading && streamCoalescer.isStreamActive()) {
            LOG.debug("Suppressing showLoading(false) during active streaming");
            return;
        }
        jsTarget.callJavaScript("showLoading", String.valueOf(loading));
        // Show error in status bar only (not as toast) to avoid duplicate notifications.
        if (error != null && !error.isEmpty()) {
            jsTarget.callJavaScript("updateStatus", JsUtils.escapeJs("Error: " + error));
        }
        if (!busy && !loading) {
            ApplicationManager.getApplication().invokeLater(() -> {
                if (!isInactive()) {
                    VirtualFileManager.getInstance().asyncRefresh(null);
                }
            });
        }
    }

    @Override
    public void onStatusMessage(String message) {
        if (isInactive() || message == null || message.trim().isEmpty()) {
            return;
        }
        jsTarget.callJavaScript("updateStatus", JsUtils.escapeJs(message));
    }

    @Override
    public void onSessionIdReceived(String sessionId) {
        if (isInactive() || sessionId == null || sessionId.trim().isEmpty()) {
            return;
        }
        // Atomic check-and-record: concurrent emissions of the same id are
        // forwarded exactly once.
        if (sessionId.equals(lastSessionId.getAndSet(sessionId))) {
            return;
        }
        LOG.info("Session ID: " + sessionId);
        jsTarget.callJavaScript("setSessionId", JsUtils.escapeJs(sessionId));
    }

    @Override
    public void onThinkingStatusChanged(boolean isThinking) {
        if (isInactive()) {
            return;
        }
        // 思考区 off → 抑制思考指示灯(避免模型思考时 UI 误亮"思考中")。
        if (!turnPushGate.shouldEmitThinking()) {
            return;
        }
        jsTarget.callJavaScript("showThinkingStatus", String.valueOf(isThinking));
        LOG.debug("Thinking status changed: " + isThinking);
    }

    @Override
    public void onSlashCommandsReceived(List<String> slashCommands) {
        // No longer send old-format (string array) commands to the frontend.
        // Reasons:
        // 1. The full command list (with descriptions) was already fetched from getSlashCommands() during init.
        // 2. The commands received here are in old format (names only, no descriptions).
        // 3. Sending to frontend would overwrite the full command list, losing descriptions.
        int incomingCount = slashCommands != null ? slashCommands.size() : 0;
        LOG.debug("onSlashCommandsReceived called (old format, ignored). incoming=" + incomingCount);

        if (slashCommands != null && !slashCommands.isEmpty() && !slashCommandsFetchedSupplier.getAsBoolean()) {
            LOG.debug("Received " + incomingCount + " slash commands (old format), but keeping existing commands with descriptions");
        }
    }

    @Override
    public void onTaskEvent(String eventJson) {
        if (isInactive() || eventJson == null || eventJson.isBlank()) {
            return;
        }
        jsTarget.callJavaScript("onTaskEvent", JsUtils.escapeJs(eventJson));
    }

    @Override
    public void onSummaryReceived(String summary) {
        LOG.debug("Summary received: " + (summary != null ? summary.substring(0, Math.min(50, summary.length())) : "null"));
        if (isInactive() || summary == null || summary.trim().isEmpty()) {
            return;
        }
        jsTarget.callJavaScript("showSummary", JsUtils.escapeJs(summary));
    }

    @Override
    public void onNodeLog(String log) {
        LOG.debug("Node log: " + (log != null ? log.substring(0, Math.min(100, log.length())) : "null"));
    }

    // ===== Streaming callback methods =====

    @Override
    public void onResponsePhase(AssistantResponseStatusPayload payload) {
        if (isInactive() || payload == null) {
            return;
        }
        if (AssistantResponsePhase.QUEUED.value().equals(payload.phase()) || responseStatusTurnStartedAtMillis <= 0L) {
            responseStatusTurnStartedAtMillis = System.currentTimeMillis();
        }
        if (payload.providerLabel() != null && !payload.providerLabel().trim().isEmpty()) {
            responseStatusProviderLabel = payload.providerLabel().trim();
        }
        // 同 phase 连续去重:CLI 路径中 SessionSendService 的 CONNECTING 与 CliSession 上报的
        // CONNECTING 中间隔 MCP_SYNCING(不连续),不会误杀;真正的连续重复(同 phase 反复触发)才跳过。
        if (payload.phase().equals(lastSentResponsePhase)) {
            return;
        }
        // 统一用 responseStatusTurnStartedAtMillis(QUEUED 时设)重算 elapsedMs,使
        // MCP_SYNCING/CONNECTING(handler 传 0)与 UNDERSTANDING(adapter 自发)共享同一 turn 起点。
        long elapsedMs = responseStatusTurnStartedAtMillis > 0
                ? Math.max(0L, System.currentTimeMillis() - responseStatusTurnStartedAtMillis)
                : payload.elapsedMs();
        AssistantResponseStatusPayload normalized = new AssistantResponseStatusPayload(
                payload.phase(), payload.providerLabel(), payload.title(), payload.description(),
                payload.descriptionKey(), payload.attempt(), payload.maxRetries(),
                elapsedMs, payload.active());
        sendResponsePhase(normalized);
    }

    @Override
    public void onStreamStart() {
        if (isInactive()) {
            return;
        }
        if (responseStatusTurnStartedAtMillis <= 0L) {
            responseStatusTurnStartedAtMillis = System.currentTimeMillis();
        }
        thinkingPhaseSent = false;
        respondingPhaseSent = false;
        assistantActivityObserved = false;
        toolingPhaseSent = false;
        // 开启新一轮流:递增 generation 令牌,令上一轮残留的 stale streamEnd 双路径回调全部失效,
        // 避免它们用上一轮的 sequence 误发 streamEnd(会提前结束本轮流)。
        // Cancel any stale fallback alarm from the previous turn to prevent
        // it from firing during the new turn's streaming phase.
        streamEndFallbackAlarm.cancelAllRequests();
        streamEndStarted.set(false);
        streamEndSignalSent.set(false);
        streamGeneration.incrementAndGet();
        // 快照读取本 turn 的流式/思考区开关值,并清上一 turn 残留 buffer。
        // 中途切开关从下一个 turn 生效(整 turn 用同一快照值)。
        turnPushGate.onTurnStart();
        contentDeltaThrottler.reset();
        thinkingDeltaThrottler.reset();
        // The queue preserves this lifecycle edge ahead of all following deltas.
        jsTarget.callJavaScript("showLoading", "true");
        jsTarget.callJavaScript("onStreamStart");
        streamCoalescer.onStreamStart();
        sendResponsePhaseForCurrentTurn(AssistantResponsePhase.UNDERSTANDING);
        LOG.debug("Stream started - notified frontend with loading=true");
    }

    @Override
    public void onStreamEnd() {
        if (isInactive() || !streamEndStarted.compareAndSet(false, true)) {
            return;
        }
        // 捕获本轮 generation:flush 回调可能在慢速 JCEF 下延迟到下一轮才执行,
        // 届时 generation != streamGeneration,该 stale 回调被丢弃,防止跨轮误发 streamEnd。
        final long generation = streamGeneration.get();

        // Each step is wrapped in safeRun so that a failure in one step
        // (e.g., flushNow throwing due to a disposed throttler, or JCEF
        // rejecting a large payload) does not prevent the critical
        // onStreamEnd signal from reaching the frontend.
        // 流式 off 时先把 gate 缓冲的本 turn 全量 content 推给前端(先于 throttler 残留与 message 快照),
        // 保证前端在收到 stream-end 信号前已拿到完整内容。流式 on 时为 no-op(gate 未缓冲)。
        safeRun("turnPushGate.flushContent", turnPushGate::flushContent);
        safeRun("contentDeltaThrottler.flushNow", contentDeltaThrottler::flushNow);
        safeRun("thinkingDeltaThrottler.flushNow", thinkingDeltaThrottler::flushNow);

        // 流式 off 时本轮全量经 flushContent 到达;此处兜底最后一帧后再通知一次,
        // 保证后台 tab 的未读红点覆盖「整轮无增量、仅收尾快照」的场景。
        if (assistantActivityObserved) {
            notifyAssistantActivity();
        }

        streamCoalescer.flush(sequence -> {
            if (generation != streamGeneration.get()
                    || !streamEndSignalSent.compareAndSet(false, true)) {
                return;
            }
            streamEndFallbackAlarm.cancelAllRequests();
            sendStreamEndToFrontend(sequence, generation);
        });
        safeRun("streamCoalescer.onStreamEnd", streamCoalescer::onStreamEnd);

        // ── Dual-path onStreamEnd delivery ──
        //
        // Primary path: chain onStreamEnd inside the flush callback above. The
        // callback runs *after* the final message snapshot has been queued,
        // guaranteeing the frontend receives the snapshot before stream-end.
        //
        // Fallback path: an independent Alarm re-checked until the snapshot
        // build settles, covering a silently failing flush pipeline (JCEF large
        // payload rejection, disposed browser, JSON serialization failure).
        //
        // The frontend's onStreamEnd is idempotent (per-turn guard), so receiving
        // both signals is harmless — only the first takes effect.
        streamEndFallbackAlarm.cancelAllRequests();
        scheduleStreamEndFallback(generation);
    }

    private void scheduleStreamEndFallback(long generation) {
        streamEndFallbackAlarm.addRequest(() -> {
            if (generation != streamGeneration.get()
                    || streamEndSignalSent.get()
                    || isInactive()) {
                return;
            }
            if (streamCoalescer.isSnapshotBuildPending()) {
                scheduleStreamEndFallback(generation);
                return;
            }
            if (!streamEndSignalSent.compareAndSet(false, true)) {
                return;
            }
            LOG.warn("Stream end signal delivered via fallback after snapshot serialization stalled");
            sendStreamEndToFrontend(-1L, generation);
        }, STREAM_END_FALLBACK_DELAY_MS);
    }

    @Override
    public void onStreamCompleted() {
        if (isInactive()) {
            return;
        }
        if (streamEndCallback != null) {
            safeRun("streamEndCallback", streamEndCallback);
        }
    }

    /**
     * Send the stream-end signal after the final snapshot has entered the webview queue.
     *
     * @param sequence final snapshot sequence, or -1 when the fallback is used
     * @param generation stream generation that owns the signal
     */
    private void sendStreamEndToFrontend(long sequence, long generation) {
        if (isInactive() || generation != streamGeneration.get()) {
            LOG.debug("Skipping stale stream-end signal (sequence=" + sequence + ")");
            return;
        }
        sendResponsePhaseForCurrentTurn(AssistantResponsePhase.DONE);
        safeRun("callJavaScript(onStreamEnd)", () ->
                jsTarget.callJavaScript("onStreamEnd", String.valueOf(sequence)));
        safeRun("callJavaScript(showLoading, false)", () ->
                jsTarget.callJavaScript("showLoading", "false"));
        LOG.debug("Stream ended - notified frontend (sequence=" + sequence + ")");
        responseStatusTurnStartedAtMillis = 0L;
    }

    private void sendResponsePhaseForCurrentTurn(AssistantResponsePhase phase) {
        String providerLabel = responseStatusProviderLabel;
        AssistantResponseStatusPayload payload = AssistantResponseStatusPayload.forProviderLabel(
                phase,
                providerLabel,
                responseStatusTurnStartedAtMillis
        );
        sendResponsePhase(payload);
    }

    private void sendResponsePhase(AssistantResponseStatusPayload payload) {
        lastSentResponsePhase = payload.phase();
        String json = GsonHolder.GSON.toJson(payload);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (isInactive()) {
                return;
            }
            jsTarget.dispatchEvent(DownstreamEvent.STREAM_RESPONSE_PHASE.value(), json);
        });
    }

    private static void safeRun(String label, Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            LOG.warn(label + " failed: " + e.getMessage(), e);
        }
    }

    /** 观察文本 delta 与收尾快照,不新增浏览器往返(委托侧自行合并高频通知)。 */
    private void notifyAssistantActivity() {
        assistantActivityObserved = true;
        safeRun("assistant activity notification", jsTarget::onAssistantActivity);
    }

    @Override
    public void onContentDelta(String delta) {
        if (isInactive()) {
            return;
        }
        if (!respondingPhaseSent) {
            respondingPhaseSent = true;
            sendResponsePhaseForCurrentTurn(AssistantResponsePhase.RESPONDING);
        }
        // 流式 on → gate 透传,交现有 throttler 增量节流;
        // 流式 off → gate 缓冲到 per-turn buffer,不下发 throttler,turn/段边界一次性 flush 全量。
        if (turnPushGate.onContentDelta(delta)) {
            contentDeltaThrottler.append(delta);
        }
        // 真实 delta 路径:后台 tab 的未读信号(恢复磁盘历史不走这里,不会误标)。
        notifyAssistantActivity();
    }

    @Override
    public void onThinkingDelta(String delta) {
        if (isInactive()) {
            return;
        }
        if (!thinkingPhaseSent) {
            thinkingPhaseSent = true;
            sendResponsePhaseForCurrentTurn(AssistantResponsePhase.THINKING);
        }
        // 思考区 off → 丢弃 thinking delta(模型照常思考,只控推送/显示);
        // 思考区 on → 透传现有 throttler。
        if (!turnPushGate.shouldEmitThinking()) {
            return;
        }
        thinkingDeltaThrottler.append(delta);
    }

    @Override
    public void onBlockReset() {
        if (isInactive()) {
            return;
        }
        if (!toolingPhaseSent) {
            toolingPhaseSent = true;
            sendResponsePhaseForCurrentTurn(AssistantResponsePhase.TOOLING);
        }
        // 段边界(tool-use 循环):先 flush 本段所有缓冲,再 reset throttlers。
        // 流式 on 时最后一批 delta 可能仍在 33ms throttler 中;直接 reset 会丢失段尾文本。
        // 流式 off 时 content delta 由 turnPushGate 缓冲。每段分别 flush,避免跨 tool-use 块串成一段。
        safeRun("turnPushGate.flushContent", turnPushGate::flushContent);
        safeRun("contentDeltaThrottler.flushNow", contentDeltaThrottler::flushNow);
        safeRun("thinkingDeltaThrottler.flushNow", thinkingDeltaThrottler::flushNow);
        // Reset throttler timestamps for the next block after pending deltas have been delivered.
        contentDeltaThrottler.reset();
        thinkingDeltaThrottler.reset();
        jsTarget.callJavaScript("onBlockReset");
        LOG.debug("Block reset sent to frontend - streaming refs cleared");
    }

    @Override
    public void onUsageUpdate(int usedTokens, int maxTokens) {
        if (isInactive()) {
            return;
        }
        int safeUsedTokens = normalizeUsageValue(usedTokens);
        int safeMaxTokens = normalizeUsageValue(maxTokens);
        double percentage = calculateUsagePercentage(safeUsedTokens, safeMaxTokens);
        String json = String.format("{\"percentage\":%.2f,\"usedTokens\":%d,\"maxTokens\":%d}",
                percentage, safeUsedTokens, safeMaxTokens);
        jsTarget.callJavaScript("onUsageUpdate", JsUtils.escapeJs(json));
        LOG.debug("Usage update sent to frontend: " + safeUsedTokens + "/" + safeMaxTokens);
    }

    /**
     * Keep usage counters non-negative before they cross the JavaScript bridge.
     * Malformed or incomplete usage payloads must not produce negative values
     * in the context tooltip.
     */
    static int normalizeUsageValue(int value) {
        return Math.max(0, value);
    }

    /**
     * Calculate a bounded usage percentage for the context indicator.
     */
    static double calculateUsagePercentage(int usedTokens, int maxTokens) {
        if (maxTokens <= 0) {
            return 0.0;
        }
        double percentage = usedTokens * 100.0 / maxTokens;
        return Math.max(0.0, Math.min(100.0, percentage));
    }

    @Override
    public void onUsageUpdate(String usageJson) {
        if (isInactive()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (isInactive()) {
                return;
            }
            jsTarget.callJavaScript("onUsageUpdate", JsUtils.escapeJs(usageJson));
            LOG.debug("Detailed usage update sent to frontend");
        });
    }

    @Override
    public void onUserMessageUuidPatched(String content, String uuid) {
        if (isInactive()) {
            return;
        }
        jsTarget.callJavaScript("patchMessageUuid", JsUtils.escapeJs(content), JsUtils.escapeJs(uuid));
    }

    @Override
    public void onUserMessageUuidPatched(String content, String uuid, boolean rewindable) {
        if (isInactive()) {
            return;
        }
        jsTarget.callJavaScript(
                "patchMessageUuid",
                JsUtils.escapeJs(content),
                JsUtils.escapeJs(uuid),
                String.valueOf(rewindable));
    }

    @Override
    public void onQueueDisplayStateChanged(ClaudeSession.SessionCallback.QueueDisplayState state, int aheadCount) {
        if (isInactive()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (isInactive()) {
                return;
            }
            String normalizedState = state != null ? state.name() : ClaudeSession.SessionCallback.QueueDisplayState.NONE.name();
            jsTarget.callJavaScript("showQueueStatus", JsUtils.escapeJs(normalizedState), String.valueOf(Math.max(0, aheadCount)));
        });
    }

    @Override
    public void onProtocolEvent(String type, String payloadJson) {
        if (isInactive()) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!isInactive()) {
                jsTarget.dispatchEvent(type, payloadJson);
            }
        });
    }
    /**
     * Dispose internal resources. Call when the parent window is disposed.
     */
    public void dispose() {
        deactivate();
        try {
            streamEndFallbackAlarm.dispose();
        } catch (Exception e) {
            LOG.warn("Failed to dispose streamEndFallbackAlarm: " + e.getMessage());
        }
    }
}

