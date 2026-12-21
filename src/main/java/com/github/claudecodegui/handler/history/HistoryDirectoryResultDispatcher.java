package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.payload.HistoryDirectoryResultPayloadField;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.List;

/**
 * 提问目录结果派发(B2):索引/seek 两类应答共用一个下行事件,前端按 requestId
 * 关联。任何失败路径(校验不过、读盘异常、会话已切换前的同步失败)都必须应答
 * error——静默丢弃会让前端干等超时(远程 919369b78 同因修复)。
 */
final class HistoryDirectoryResultDispatcher {

    /** 与远程一致的 requestId 形约束:限长,防把任意文本塞进回执关联键。 */
    private static final String REQUEST_ID_PATTERN = "[a-zA-Z0-9_-]{1,100}";

    private HistoryDirectoryResultDispatcher() {
    }

    static boolean isValidRequestId(String requestId) {
        return requestId != null && requestId.matches(REQUEST_ID_PATTERN);
    }

    static void dispatchError(HandlerContext context, String requestId, String sessionId, String error) {
        JsonObject payload = new JsonObject();
        payload.addProperty(HistoryDirectoryResultPayloadField.REQUEST_ID.wireKey(), requestId);
        payload.addProperty(HistoryDirectoryResultPayloadField.SESSION_ID.wireKey(), sessionId);
        payload.addProperty(HistoryDirectoryResultPayloadField.ERROR.wireKey(),
                error != null && !error.isBlank() ? error : "unknown error");
        context.dispatchEvent(
                DownstreamEvent.HISTORY_DIRECTORY_RESULT.value(),
                GsonHolder.GSON.toJson(payload)
        );
    }

    static void dispatchIndex(HandlerContext context, String requestId, String sessionId,
                              List<HistoryPrompt> prompts) {
        JsonObject payload = new JsonObject();
        payload.addProperty(HistoryDirectoryResultPayloadField.REQUEST_ID.wireKey(), requestId);
        payload.addProperty(HistoryDirectoryResultPayloadField.SESSION_ID.wireKey(), sessionId);
        payload.add(HistoryDirectoryResultPayloadField.PROMPTS.wireKey(),
                JsonParser.parseString(GsonHolder.GSON.toJson(prompts)));
        context.dispatchEvent(
                DownstreamEvent.HISTORY_DIRECTORY_RESULT.value(),
                GsonHolder.GSON.toJson(payload)
        );
    }

    static void dispatchTurn(HandlerContext context, String requestId, String sessionId,
                             String messagesJson) {
        JsonObject payload = new JsonObject();
        payload.addProperty(HistoryDirectoryResultPayloadField.REQUEST_ID.wireKey(), requestId);
        payload.addProperty(HistoryDirectoryResultPayloadField.SESSION_ID.wireKey(), sessionId);
        payload.add(HistoryDirectoryResultPayloadField.MESSAGES.wireKey(),
                JsonParser.parseString(messagesJson));
        context.dispatchEvent(
                DownstreamEvent.HISTORY_DIRECTORY_RESULT.value(),
                GsonHolder.GSON.toJson(payload)
        );
    }
}
