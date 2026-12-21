package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.provider.common.SessionHistoryPageSlicer;
import com.github.claudecodegui.session.MessageParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/**
 * 提问目录条目(B2 跨分页提问导航):轮号 + 稳定 id + 展示文本。
 *
 * <p>轮号与 {@link SessionHistoryPageSlicer} 的轮边界同源(第 n 个 human user 消息
 * = 第 n 轮),seek 按轮号切片。id 优先取磁盘 uuid,缺失时回退 {@code turn-<n>}
 * (transcript 追加写,既有轮号稳定,足以承载 seek 身份)。text 只取展示文本
 * (不含工具载荷/图片字节):顶层 content → 同切片器读取序的 raw 内容回退。
 */
public record HistoryPrompt(int turn, String id, String text) {

    /** 从全量前端格式消息提取提问目录(三家 provider reader 同为前端格式,provider 无关)。 */
    public static List<HistoryPrompt> fromMessages(List<JsonObject> messages) {
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        MessageParser parser = new MessageParser();
        List<HistoryPrompt> prompts = new ArrayList<>();
        int turn = 0;
        for (JsonObject message : messages) {
            if (!SessionHistoryPageSlicer.isHumanUserMessage(message)) {
                continue;
            }
            prompts.add(new HistoryPrompt(turn, promptId(message, turn), promptText(message, parser)));
            turn++;
        }
        return List.copyOf(prompts);
    }

    private static String promptId(JsonObject message, int turn) {
        if (message != null && message.get("raw") instanceof JsonObject raw
                && raw.get("uuid") instanceof JsonPrimitive uuid
                && uuid.isString()
                && !uuid.getAsString().isBlank()) {
            return uuid.getAsString();
        }
        return "turn-" + turn;
    }

    private static String promptText(JsonObject message, MessageParser parser) {
        if (message == null) {
            return "";
        }
        String text = null;
        try {
            text = parser.extractMessageContent(message);
        } catch (Exception ignored) {
            // 回退到 raw 扫描
        }
        if (text != null && !text.isBlank()) {
            return text.trim();
        }
        return rawBlockText(message);
    }

    /** 回退文本提取:与 {@code SessionHistoryPageSlicer.rawContent} 同序(raw.content → raw.message.content)。 */
    private static String rawBlockText(JsonObject message) {
        if (!(message.get("raw") instanceof JsonObject raw)) {
            return "";
        }
        JsonElement content = raw.get("content");
        if (content == null && raw.get("message") instanceof JsonObject nested) {
            content = nested.get("content");
        }
        if (content instanceof JsonArray blocks) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement element : blocks) {
                if (element instanceof JsonObject block
                        && "text".equals(stringValue(block, "type"))
                        && block.get("text") instanceof JsonPrimitive textPrimitive
                        && textPrimitive.isString()) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(textPrimitive.getAsString());
                }
            }
            return sb.toString().trim();
        }
        if (content instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString().trim();
        }
        return "";
    }

    private static String stringValue(JsonObject object, String key) {
        if (object.get(key) instanceof JsonPrimitive primitive && primitive.isString()) {
            return primitive.getAsString();
        }
        return null;
    }
}
