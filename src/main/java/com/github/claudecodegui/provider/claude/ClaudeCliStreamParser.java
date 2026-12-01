package com.github.claudecodegui.provider.claude;

import com.github.claudecodegui.cli.common.CliConstants;
import com.github.claudecodegui.cli.common.CliSectionEmitter;
import com.github.claudecodegui.cli.common.CliErrorFormatter;
import com.github.claudecodegui.cli.common.CliOutputLimits;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.provider.common.MessageCallback;
import com.github.claudecodegui.provider.common.CliResult;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 解析 claude CLI stream-json 输出的每行 JSON，翻译为 MessageCallback 事件。
 * CLI 命令: claude -p --output-format stream-json --verbose --include-partial-messages
 *
 * 每行 JSON 格式示例:
 * - {"type":"system","subtype":"init","session_id":"..."}
 * - {"type":"stream_event","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"..."}}}
 * - {"type":"assistant","message":{"content":[{"type":"tool_use",...}]}}
 * - {"type":"result","usage":{...},"result":"..."}
 */
public class ClaudeCliStreamParser {

    private static final Logger LOG = Logger.getInstance(ClaudeCliStreamParser.class);

    private final Gson gson;

    // 状态跟踪，确保 stream_start/message_start 只发送一次
    private boolean streamStarted;
    private boolean messageStarted;
    private boolean thinkingActive;
    private final StringBuilder pendingTextBlock = new StringBuilder();
    private boolean textBlockAfterToolStructure;
    private boolean nextTextBlockIsAfterToolStructure;
    private boolean readToolUseSeen;
    private boolean imageReadToolUseSeen;
    private boolean imageToolResultSeen;
    private boolean imageUnderstandingObserved;
    private TextBlockRoute currentTextBlockRoute = TextBlockRoute.NONE;
    /** 本运行是否已有正文文本经增量/缓冲路径流过;false 时 assistant snapshot 的 text 块是唯一来源。 */
    private boolean textDeltaStreamed;
    private final Set<String> emittedToolUseIds = new LinkedHashSet<>();
    private final Map<Integer, PendingToolUse> pendingToolUses = new LinkedHashMap<>();

    private static final String UNSUPPORTED_IMAGE_MESSAGE = "__I18N__:aiBridge.unsupportedImageVision";

    /**
     * 每次新请求前重置状态。
     */
    public void resetState() {
        streamStarted = false;
        textDeltaStreamed = false;
        messageStarted = false;
        thinkingActive = false;
        textBlockAfterToolStructure = false;
        nextTextBlockIsAfterToolStructure = false;
        readToolUseSeen = false;
        imageReadToolUseSeen = false;
        imageToolResultSeen = false;
        imageUnderstandingObserved = false;
        currentTextBlockRoute = TextBlockRoute.NONE;
        emittedToolUseIds.clear();
        pendingToolUses.clear();
        pendingTextBlock.setLength(0);
    }

    public ClaudeCliStreamParser(Gson gson) {
        this.gson = gson;
    }

    private void handleStreamEvent(
            JsonObject obj,
            MessageCallback callback,
            StringBuilder assistantContent,
            boolean suppressThinking
    ) {
        if (!obj.has("event")) {
            return;
        }
        JsonObject event = obj.getAsJsonObject("event");
        String eventType = event.has("type") ? event.get("type").getAsString() : "";

        switch (eventType) {
            case CliConstants.MSG_MESSAGE_START:
                textBlockAfterToolStructure = false;
                nextTextBlockIsAfterToolStructure = false;
                emitStreamStartIfNeeded(callback);
                emitMessageStartIfNeeded(callback);
                break;

            case CliConstants.STREAM_CONTENT_BLOCK_START:
                if (event.has("content_block")) {
                    JsonObject block = event.getAsJsonObject("content_block");
                    String blockType = block.has("type") ? block.get("type").getAsString() : "";
                    if (CommonConstants.BLOCK_TYPE_THINKING.equals(blockType)) {
                        sectionEmitter(callback).thinkingStart();
                        thinkingActive = true;
                        currentTextBlockRoute = TextBlockRoute.NONE;
                    } else if (CommonConstants.BLOCK_TYPE_TEXT.equals(blockType)) {
                        currentTextBlockRoute = TextBlockRoute.UNKNOWN;
                        textBlockAfterToolStructure = nextTextBlockIsAfterToolStructure;
                        nextTextBlockIsAfterToolStructure = false;
                        pendingTextBlock.setLength(0);
                    } else {
                        boolean toolStructure = CommonConstants.BLOCK_TYPE_TOOL_USE.equals(blockType)
                                || CommonConstants.BLOCK_TYPE_SERVER_TOOL_USE.equals(blockType);
                        if (toolStructure) {
                            flushPendingTextBlock(callback, assistantContent, false);
                        }
                        currentTextBlockRoute = TextBlockRoute.NONE;
                        if (toolStructure) {
                            nextTextBlockIsAfterToolStructure = true;
                            if (CommonConstants.BLOCK_TYPE_TOOL_USE.equals(blockType)) {
                                beginPendingToolUse(readIntField(event, CommonConstants.JSON_KEY_INDEX), block);
                            } else {
                                emitServerToolUse(block, callback);
                            }
                        }
                    }
                }
                break;

            case CliConstants.STREAM_CONTENT_BLOCK_DELTA:
                if (event.has("delta")) {
                    JsonObject delta = event.getAsJsonObject("delta");
                    String deltaType = delta.has("type") ? delta.get("type").getAsString() : "";
                    switch (deltaType) {
                        case CliConstants.DELTA_TEXT:
                            String text = delta.has("text") ? delta.get("text").getAsString() : "";
                            if (!text.isEmpty()) {
                                handleTextDelta(text, callback, assistantContent);
                            }
                            break;
                        case CliConstants.MSG_THINKING_DELTA:
                            String thinking = delta.has("thinking") ? delta.get("thinking").getAsString() : "";
                            if (!thinking.isEmpty()) {
                                sectionEmitter(callback).thinkingDelta(thinking);
                            }
                            break;
                        case CliConstants.DELTA_INPUT_JSON:
                            appendPendingToolInput(
                                    readIntField(event, CommonConstants.JSON_KEY_INDEX),
                                    getString(delta, CliConstants.JSON_KEY_PARTIAL_JSON)
                            );
                            break;
                        default:
                            break;
                    }
                }
                break;

            case CliConstants.STREAM_CONTENT_BLOCK_STOP:
                finalizePendingToolUse(readIntField(event, CommonConstants.JSON_KEY_INDEX), callback);
                flushPendingTextBlock(callback, assistantContent, false);
                if (thinkingActive) {
                    thinkingActive = false;
                }
                currentTextBlockRoute = TextBlockRoute.NONE;
                textBlockAfterToolStructure = false;
                break;

            case CliConstants.STREAM_MESSAGE_DELTA:
                // 包含 stop_reason 和 usage
                if (event.has("usage")) {
                    sectionEmitter(callback).usage(event.get("usage").toString());
                }
                break;

            case CliConstants.STREAM_MESSAGE_STOP:
                finalizeAllPendingToolUses(callback);
                flushPendingTextBlock(callback, assistantContent, false);
                // CLI agentic 模式下，Claude 会有多个 assistant turn（文字→工具调用→继续输出）。
                // message_stop 只是单个 turn 的结束，不是整个会话的结束。
                // 发送 message_end 清除 thinking 状态，重置 messageStarted 让下一个 turn
                // 的 message_start 能重新触发，从而在 handler 中创建新的 assistant 消息。
                sectionEmitter(callback).messageEnd();
                messageStarted = false;
                LOG.debug("[CliStreamParser] message_stop received, emitted message_end for turn boundary");
                break;

            default:
                break;
        }
    }

    /**
     * 解析一行 stream-json 输出并分发到 callback。
     */
    public void parseLine(
            String line,
            MessageCallback callback,
            CliResult result,
            StringBuilder assistantContent,
            AtomicBoolean hadSendError,
            boolean suppressThinking
    ) {
        if (line == null || line.trim().isEmpty()) {
            return;
        }

        JsonObject obj;
        try {
            obj = gson.fromJson(line.trim(), JsonObject.class);
        } catch (Exception e) {
            LOG.debug("[CliStreamParser] 非JSON行，跳过: " + line);
            return;
        }

        if (obj == null || !obj.has("type")) {
            return;
        }

        String type = obj.get("type").getAsString();

        switch (type) {
            case CommonConstants.MSG_TYPE_SYSTEM:
                handleSystem(obj, callback);
                break;
            case CliConstants.MSG_STREAM_EVENT:
                handleStreamEvent(obj, callback, assistantContent, suppressThinking);
                break;
            case CommonConstants.MSG_TYPE_ASSISTANT:
                handleAssistant(obj, callback, assistantContent);
                break;
            case CommonConstants.MSG_TYPE_USER:
                handleUser(obj, callback);
                break;
            case CliConstants.MSG_RESULT:
                handleResult(obj, callback, result, assistantContent);
                break;
            default:
                LOG.debug("[CliStreamParser] 未知类型: " + type);
                break;
        }
    }

    private void handleSystem(JsonObject obj, MessageCallback callback) {
        String subtype = obj.has("subtype") ? obj.get("subtype").getAsString() : "";

        if (CliConstants.SUBTYPE_INIT.equals(subtype)) {
            // 提取 session_id
            if (obj.has("session_id")) {
                String sessionId = obj.get("session_id").getAsString();
                sectionEmitter(callback).sessionId(sessionId);
            }
            emitStreamStartIfNeeded(callback);
            emitMessageStartIfNeeded(callback);
        } else if (CliConstants.SUBTYPE_API_RETRY.equals(subtype)) {
            // API 端点 5xx/529 过载:CLI 静默指数退避重试(最多 10 次、总挂起可达数分钟),
            // 不上报则前端一直停在"正在理解问题"无任何感知(2026-08-18 BigModel 529 实测)。
            emitApiRetryNotice(obj, callback);
        } else if ("rate_limit".equals(subtype) && obj.has("rate_limit_info")) {
            // Claude 订阅用量(真实 OAuth 后端输出 system subtype=rate_limit,代理后端无):
            // cache rate_limit_info 供 get_claude_plan_usage 轮询下发到 ContextBar plan-usage bar。
            // 不输出时 cache 不触发,resolvePlanUsagePayload 返回 unavailable,bar 隐藏(符合 upstream 设计)。
            ClaudePlanUsageService.cacheRateLimitInfo(obj.getAsJsonObject("rate_limit_info"));
        }
        // subtype="status" (如 "requesting") 跳过
    }

    /** api_retry 去重:同一 attempt 只下发一次(防连发刷屏);attempt 递增即每次重试都提示。 */
    private int lastApiRetryAttempt = -1;

    private void emitApiRetryNotice(JsonObject obj, MessageCallback callback) {
        int attempt = readIntField(obj, "attempt");
        if (attempt > 0 && attempt == lastApiRetryAttempt) {
            return; // 同一 attempt 已下发,防连发刷屏
        }
        lastApiRetryAttempt = attempt;
        int maxRetries = readIntField(obj, "max_retries");
        String errorStatus = getString(obj, "error_status");
        String error = getString(obj, "error");
        StringBuilder text = new StringBuilder("API 服务暂时不可用");
        if (errorStatus != null && !errorStatus.isBlank()) {
            text.append("(HTTP ").append(errorStatus);
            if (error != null && !error.isBlank()) {
                text.append(" ").append(error);
            }
            text.append(")");
        }
        if (attempt > 0) {
            text.append(",CLI 正在自动重试(第 ").append(attempt);
            if (maxRetries > 0) {
                text.append("/").append(maxRetries);
            }
            text.append(" 次),期间对话会挂起,请稍候或中断后重发");
        }
        sectionEmitter(callback).status(text.toString());
        // 把 attempt/max 编码进 phase content(api_retry:attempt:max),透传给 handler,
        // 由 AssistantResponseStatusPayload.forApiRetry 注入顶部状态卡的重试计数;
        // 每次 attempt 递增都下发,使顶部状态卡持续刷新"正在重连 N/M"。
        String phaseContent = CliConstants.PHASE_API_RETRY + ":" + attempt + ":" + maxRetries;
        callback.onMessage(CliConstants.MSG_RESPONSE_PHASE, phaseContent);
    }

    private static int readIntField(JsonObject obj, String key) {
        try {
            return obj.has(key) && obj.get(key).isJsonPrimitive()
                    ? obj.get(key).getAsInt() : -1;
        } catch (Exception e) {
            return -1;
        }
    }

    private void handleAssistant(JsonObject obj, MessageCallback callback, StringBuilder assistantContent) {
        if (!obj.has("message")) {
            return;
        }
        JsonObject message = obj.getAsJsonObject("message");
        if (!message.has("content")) {
            return;
        }
        JsonArray content = message.getAsJsonArray("content");
        for (JsonElement elem : content) {
            JsonObject block = elem.getAsJsonObject();
            String blockType = block.has("type") ? block.get("type").getAsString() : "";
            if (CommonConstants.BLOCK_TYPE_TOOL_USE.equals(blockType)) {
                nextTextBlockIsAfterToolStructure = true;
                emitToolUse(block, callback);
            } else if (CommonConstants.BLOCK_TYPE_SERVER_TOOL_USE.equals(blockType)) {
                nextTextBlockIsAfterToolStructure = true;
                emitServerToolUse(block, callback);
            } else if (CommonConstants.BLOCK_TYPE_TEXT.equals(blockType)) {
                // 中转只流 thinking、正文只在 assistant snapshot 给出时:正文从未增量流过,
                // snapshot 即唯一来源,折入并按既有 result 兜底同款路径下发(上游 c3c4a68e9 的
                // 按 kind 落盘门)。折叠后置位,后续 snapshot 事件不再重复折入。
                if (!textDeltaStreamed) {
                    String text = getString(block, "text");
                    if (text != null && !text.isEmpty()) {
                        String accepted = CliOutputLimits.appendBounded(
                                assistantContent, text, CliOutputLimits.MAX_ASSISTANT_CHARS);
                        if (!accepted.isEmpty()) {
                            textDeltaStreamed = true;
                            markImageUnderstandingObserved(accepted);
                            sectionEmitter(callback).content(accepted);
                        }
                    }
                }
            }
            // text 已流过增量时,snapshot 的 text 块跳过,避免与增量重复
        }
    }

    private void beginPendingToolUse(int index, JsonObject block) {
        JsonObject pendingBlock = block == null
                ? new JsonObject()
                : CliOutputLimits.boundedJsonObjectCopy(block);
        pendingToolUses.put(index, new PendingToolUse(pendingBlock, new StringBuilder()));
    }

    private void appendPendingToolInput(int index, String partialJson) {
        if (partialJson == null || partialJson.isEmpty()) {
            return;
        }
        PendingToolUse pending = findPendingToolUse(index);
        if (pending == null) {
            return;
        }
        CliOutputLimits.appendBounded(
                pending.partialJson(), partialJson, CliOutputLimits.MAX_RAW_JSON_CHARS);
    }

    private PendingToolUse findPendingToolUse(int index) {
        PendingToolUse pending = pendingToolUses.get(index);
        if (pending == null && pendingToolUses.size() == 1) {
            return pendingToolUses.values().iterator().next();
        }
        return pending;
    }

    private PendingToolUse removePendingToolUse(int index) {
        PendingToolUse pending = pendingToolUses.remove(index);
        if (pending == null && pendingToolUses.size() == 1) {
            Integer onlyIndex = pendingToolUses.keySet().iterator().next();
            return pendingToolUses.remove(onlyIndex);
        }
        return pending;
    }

    private void finalizePendingToolUse(int index, MessageCallback callback) {
        PendingToolUse pending = removePendingToolUse(index);
        if (pending != null) {
            finalizePendingToolUse(pending, callback);
        }
    }

    private void finalizeAllPendingToolUses(MessageCallback callback) {
        PendingToolUse[] pending = pendingToolUses.values().toArray(new PendingToolUse[0]);
        pendingToolUses.clear();
        for (PendingToolUse toolUse : pending) {
            finalizePendingToolUse(toolUse, callback);
        }
    }

    private void finalizePendingToolUse(PendingToolUse pending, MessageCallback callback) {
        JsonObject block = pending.block();
        if (pending.partialJson().length() > 0) {
            JsonObject input = new JsonObject();
            try {
                JsonElement parsed = gson.fromJson(pending.partialJson().toString(), JsonElement.class);
                if (parsed != null && parsed.isJsonObject()) {
                    input = parsed.getAsJsonObject();
                } else {
                    LOG.warn("[CliStreamParser] Tool input delta did not resolve to a JSON object");
                }
            } catch (Exception e) {
                LOG.warn("[CliStreamParser] Truncated tool input delta; finalizing with empty input");
            }
            block.add(CommonConstants.JSON_KEY_INPUT, input);
        } else if (!block.has(CommonConstants.JSON_KEY_INPUT)
                || !block.get(CommonConstants.JSON_KEY_INPUT).isJsonObject()) {
            block.add(CommonConstants.JSON_KEY_INPUT, new JsonObject());
        }
        emitToolUse(block, callback);
    }
    private void emitServerToolUse(JsonObject block, MessageCallback callback) {
        emitToolUse(normalizeServerToolUse(block), callback);
    }

    private void emitToolUse(JsonObject block, MessageCallback callback) {
        if (block == null) {
            return;
        }
        String id = getString(block, CommonConstants.JSON_KEY_ID);
        if (id != null && !id.isBlank() && !emittedToolUseIds.add(id)) {
            return;
        }
        if (CliConstants.TOOL_NAME_READ.equals(getString(block, CommonConstants.JSON_KEY_NAME))) {
            readToolUseSeen = true;
            if (isImagePath(getToolUseFilePath(block))) {
                imageReadToolUseSeen = true;
            }
        }
        sectionEmitter(callback).toolUse(block);
    }

    private JsonObject normalizeServerToolUse(JsonObject block) {
        JsonObject normalized = block == null
                ? new JsonObject()
                : CliOutputLimits.boundedJsonObjectCopy(block);
        normalized.addProperty(CommonConstants.JSON_KEY_TYPE, CommonConstants.BLOCK_TYPE_TOOL_USE);

        String name = getString(normalized, CommonConstants.JSON_KEY_NAME);
        if (name == null || name.isBlank()) {
            name = getString(normalized, "tool_name");
        }
        if (name == null || name.isBlank()) {
            name = "server_tool";
        }
        normalized.addProperty(CommonConstants.JSON_KEY_NAME, name);

        if (!normalized.has(CommonConstants.JSON_KEY_ID) || normalized.get(CommonConstants.JSON_KEY_ID).isJsonNull()) {
            String id = getString(normalized, "tool_use_id");
            if (id == null || id.isBlank()) {
                id = "server_tool_" + Integer.toHexString(normalized.toString().hashCode());
            }
            normalized.addProperty(CommonConstants.JSON_KEY_ID, id);
        }

        if (!normalized.has(CommonConstants.JSON_KEY_INPUT) || !normalized.get(CommonConstants.JSON_KEY_INPUT).isJsonObject()) {
            JsonObject input = new JsonObject();
            input.addProperty("source", CommonConstants.BLOCK_TYPE_SERVER_TOOL_USE);
            normalized.add(CommonConstants.JSON_KEY_INPUT, input);
        }

        return normalized;
    }

    private void handleUser(JsonObject obj, MessageCallback callback) {
        if (obj.has("message")) {
            JsonObject message = obj.getAsJsonObject("message");
            if (message.has("content")) {
                JsonArray content = message.getAsJsonArray("content");
                for (JsonElement elem : content) {
                    JsonObject block = elem.getAsJsonObject();
                    String blockType = block.has("type") ? block.get("type").getAsString() : "";
                    if (CommonConstants.BLOCK_TYPE_TOOL_RESULT.equals(blockType)) {
                        nextTextBlockIsAfterToolStructure = true;
                        if (imageReadToolUseSeen && containsImageToolResult(block)) {
                            imageToolResultSeen = true;
                        }
                        sectionEmitter(callback).toolResult(block);
                    }
                }
            }
        }
    }

    private void handleResult(JsonObject obj, MessageCallback callback, CliResult result, StringBuilder assistantContent) {
        finalizeAllPendingToolUses(callback);
        flushPendingTextBlock(callback, assistantContent, false);
        String resultText = null;

        // 提取 usage
        if (obj.has("usage")) {
            String usageRaw = obj.get("usage").toString();
            sectionEmitter(callback).usage(usageRaw);
        }

        boolean isErrorResult = obj.has("is_error") && obj.get("is_error").isJsonPrimitive() && obj.get("is_error").getAsBoolean();

        // 提取 result 文本（最终完整回复）
        if (!isErrorResult && obj.has("result")) {
            resultText = obj.get("result").getAsString();
            if (!resultText.isEmpty() && assistantContent.length() == 0) {
                // 没有通过 delta 收到内容时，使用 result
                String accepted = CliOutputLimits.appendBounded(
                        assistantContent, resultText, CliOutputLimits.MAX_ASSISTANT_CHARS);
                markImageUnderstandingObserved(accepted);
                sectionEmitter(callback).content(accepted);
            }
        }

        // 提取 session_id（可能和 init 中的一致）
        if (obj.has("session_id")) {
            String sessionId = obj.get("session_id").getAsString();
            sectionEmitter(callback).sessionId(sessionId);
        }

        // result 是 CLI 会话的最终事件，在这里发送 stream_end 和 message_end。
        // 不能在 message_stop 时发送 stream_end，因为 agentic 模式下
        // 可能有多个 assistant turn（工具调用 → 结果 → 继续输出），
        // message_stop 只是单个 turn 的结束。
        CliSectionEmitter emitter = sectionEmitter(callback);
        emitter.streamEnd();
        emitter.messageEnd();

        if (isErrorResult) {
            String rawError = obj.has("result") && obj.get("result").isJsonPrimitive() ? obj.get("result").getAsString() : obj.toString();
            result.success = false;
            result.error = isLikelyUnsupportedImageResult(obj, rawError)
                    ? UNSUPPORTED_IMAGE_MESSAGE + "\n\nDetails:\n" + rawError
                    : CliErrorFormatter.formatError("Claude", rawError);
            result.finalResult = null;
            return;
        }

        if (shouldReportSilentImageFailure(resultText, assistantContent.toString())) {
            result.success = false;
            result.error = UNSUPPORTED_IMAGE_MESSAGE + "\n\nDetails:\nThe model finished without any readable image-analysis output after the image tool result was returned.";
            result.finalResult = null;
            return;
        }

        result.success = true;
        result.finalResult = assistantContent.toString();
    }

    private void handleTextDelta(String text, MessageCallback callback, StringBuilder assistantContent) {
        if (currentTextBlockRoute == TextBlockRoute.TOOL_TRACE) {
            sectionEmitter(callback).thinkingDelta(text);
            return;
        }
        if (currentTextBlockRoute == TextBlockRoute.CONTENT || currentTextBlockRoute == TextBlockRoute.NONE) {
            markImageUnderstandingObserved(text);
            emitContentDelta(text, callback, assistantContent);
            return;
        }

        CliOutputLimits.appendBounded(
                pendingTextBlock, text, CliOutputLimits.MAX_PENDING_TEXT_BLOCK_CHARS);
        String candidate = pendingTextBlock.toString();
        if (isToolTraceText(candidate)) {
            currentTextBlockRoute = TextBlockRoute.TOOL_TRACE;
            pendingTextBlock.setLength(0);
            sectionEmitter(callback).thinkingDelta(candidate);
            return;
        }
        if (!isPotentialToolTracePrefix(candidate)) {
            currentTextBlockRoute = TextBlockRoute.CONTENT;
            pendingTextBlock.setLength(0);
            emitContentDelta(candidate, callback, assistantContent);
        }
    }

    private void flushPendingTextBlock(MessageCallback callback, StringBuilder assistantContent, boolean forceToolTrace) {
        if (pendingTextBlock.length() == 0) {
            return;
        }
        String text = pendingTextBlock.toString();
        pendingTextBlock.setLength(0);
        if (forceToolTrace || currentTextBlockRoute == TextBlockRoute.TOOL_TRACE || isToolTraceText(text)) {
            sectionEmitter(callback).thinkingDelta(text);
            return;
        }
        markImageUnderstandingObserved(text);
        emitContentDelta(text, callback, assistantContent);
    }

    private void emitContentDelta(String text, MessageCallback callback, StringBuilder assistantContent) {
        textDeltaStreamed = true;
        sectionEmitter(callback).contentDelta(assistantContent, text);
    }

    private void markImageUnderstandingObserved(String text) {
        if (!imageReadToolUseSeen || imageUnderstandingObserved || text == null) {
            return;
        }
        if (containsMeaningfulImageUnderstandingText(text)) {
            imageUnderstandingObserved = true;
        }
    }

    private boolean isToolTraceText(String text) {
        String normalized = normalizeToolTraceText(text);
        if (normalized.contains("built-in tool") || normalized.contains("executing on server")) {
            return true;
        }
        if (textBlockAfterToolStructure && startsWithToolTraceLabel(normalized)) {
            return true;
        }
        return false;
    }

    private boolean isPotentialToolTracePrefix(String text) {
        String normalized = normalizeToolTraceText(text);
        if (normalized.isEmpty()) {
            return true;
        }
        if (normalized.length() > 128) {
            return false;
        }
        if (prefixMatches("built-in tool", normalized) || prefixMatches("executing on server", normalized)) {
            return true;
        }
        if (containsOnlyDecorationPrefix(text)) {
            return true;
        }
        if (textBlockAfterToolStructure) {
            return prefixMatches("input:", normalized) || prefixMatches("output:", normalized) || prefixMatches("input", normalized) || prefixMatches("output", normalized);
        }
        return false;
    }

    private boolean startsWithToolTraceLabel(String normalized) {
        return normalized.startsWith("input:") || normalized.startsWith("output:") || normalized.startsWith("input\n") || normalized.startsWith("output\n");
    }

    private boolean prefixMatches(String full, String candidate) {
        return full.startsWith(candidate) || candidate.startsWith(full);
    }

    private boolean containsOnlyDecorationPrefix(String text) {
        if (text == null) {
            return false;
        }
        String stripped = text.stripLeading();
        if (stripped.isEmpty()) {
            return true;
        }
        for (int i = 0; i < stripped.length(); i++) {
            if (Character.isLetterOrDigit(stripped.charAt(i))) {
                return false;
            }
        }
        return stripped.length() <= 8;
    }

    private String normalizeToolTraceText(String text) {
        String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT).stripLeading();
        while (!normalized.isEmpty()) {
            char ch = normalized.charAt(0);
            if (!Character.isLetterOrDigit(ch)) {
                normalized = normalized.substring(1).stripLeading();
                continue;
            }
            break;
        }
        return normalized;
    }

    private boolean containsImageToolResult(JsonObject toolResult) {
        if (toolResult == null || !toolResult.has("content")) {
            return false;
        }
        return containsImageBlock(toolResult.get("content"));
    }

    private boolean containsImageBlock(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return false;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            String type = getString(obj, "type");
            if (CommonConstants.BLOCK_TYPE_IMAGE.equals(type) || (type != null && type.startsWith("image/"))) {
                return true;
            }
            JsonObject source = obj.has("source") && obj.get("source").isJsonObject()
                    ? obj.getAsJsonObject("source")
                    : null;
            if (source != null && CommonConstants.IMAGE_SOURCE_BASE64.equals(getString(source, "type"))) {
                return true;
            }
            for (String key : obj.keySet()) {
                if (containsImageBlock(obj.get(key))) {
                    return true;
                }
            }
            return false;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                if (containsImageBlock(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isLikelyUnsupportedImageResult(JsonObject resultObject, String rawError) {
        if (!imageReadToolUseSeen) {
            return false;
        }
        Integer status = getInt(resultObject, "api_error_status");
        if (status != null && status >= 400 && status < 500) {
            return true;
        }
        String lower = rawError == null ? "" : rawError.toLowerCase(Locale.ROOT);
        return lower.contains("image")
                || lower.contains("vision")
                || lower.contains("multimodal")
                || lower.contains("content")
                || lower.contains("model_not_found")
                || lower.contains("model not found")
                || lower.contains("model")
                || lower.contains("unsupported")
                || lower.contains("invalid");
    }

    private boolean shouldReportSilentImageFailure(String resultText, String assistantText) {
        if (!imageReadToolUseSeen || imageUnderstandingObserved) {
            return false;
        }
        if (containsMeaningfulImageUnderstandingText(assistantText)) {
            return false;
        }
        return !containsMeaningfulImageUnderstandingText(resultText);
    }

    private boolean containsMeaningfulImageUnderstandingText(String text) {
        if (text == null) {
            return false;
        }
        String normalized = text.strip();
        if (normalized.isEmpty()) {
            return false;
        }
        return !isMetaImagePlanningText(normalized);
    }

    private boolean isMetaImagePlanningText(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("the user wants me to") && lower.contains("image")) {
            return true;
        }
        if (lower.contains("let me use the read tool") || lower.contains("use the read tool to inspect")) {
            return true;
        }
        if ((lower.contains("read an image file") || lower.contains("read the image") || lower.contains("inspect the image"))
                && (lower.contains("let me") || lower.contains("i need to") || lower.contains("i should"))) {
            return true;
        }
        return (text.contains("Read 工具") || text.contains("read 工具"))
                && (text.contains("查看图片") || text.contains("读取图片") || text.contains("识别图片"));
    }

    private String getToolUseFilePath(JsonObject block) {
        if (block == null || !block.has("input") || !block.get("input").isJsonObject()) {
            return null;
        }
        return getString(block.getAsJsonObject("input"), "file_path");
    }

    private boolean isImagePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return false;
        }
        String lower = filePath.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png")
                || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".gif")
                || lower.endsWith(".bmp")
                || lower.endsWith(".webp")
                || lower.endsWith(".svg");
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || key == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            return obj.get(key).getAsString();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer getInt(JsonObject obj, String key) {
        if (obj == null || key == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception ignored) {
            return null;
        }
    }

    private record PendingToolUse(JsonObject block, StringBuilder partialJson) {
    }
    private enum TextBlockRoute {
        NONE, UNKNOWN, CONTENT, TOOL_TRACE
    }

    private void emitStreamStartIfNeeded(MessageCallback callback) {
        if (!streamStarted) {
            streamStarted = true;
            sectionEmitter(callback).streamStart();
        }
    }

    private void emitMessageStartIfNeeded(MessageCallback callback) {
        if (!messageStarted) {
            messageStarted = true;
            sectionEmitter(callback).messageStart();
        }
    }

    private CliSectionEmitter sectionEmitter(MessageCallback callback) {
        return new CliSectionEmitter(callback::onMessage);
    }
}
