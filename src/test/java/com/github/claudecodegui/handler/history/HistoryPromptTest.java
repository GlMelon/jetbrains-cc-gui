package com.github.claudecodegui.handler.history;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** {@link HistoryPrompt} 提取规则:轮编号与切片器同源、uuid 优先、text 只取展示文本。 */
public class HistoryPromptTest {

    private static JsonObject userMessage(String content, String uuid) {
        JsonObject message = new JsonObject();
        message.addProperty("type", "user");
        message.addProperty("content", content);
        if (uuid != null) {
            JsonObject raw = new JsonObject();
            raw.addProperty("uuid", uuid);
            message.add("raw", raw);
        }
        return message;
    }

    private static JsonObject toolResultUserMessage() {
        JsonObject message = new JsonObject();
        message.addProperty("type", "user");
        message.addProperty("content", "[Tool: result]");
        JsonObject raw = new JsonObject();
        JsonArray blocks = new JsonArray();
        JsonObject block = new JsonObject();
        block.addProperty("type", "tool_result");
        block.addProperty("tool_use_id", "tool-1");
        blocks.add(block);
        raw.add("content", blocks);
        message.add("raw", raw);
        return message;
    }

    private static JsonObject assistantMessage(String content) {
        JsonObject message = new JsonObject();
        message.addProperty("type", "assistant");
        message.addProperty("content", content);
        return message;
    }

    @Test
    public void numbersTurnsLikeThePageSlicerAndSkipsToolResults() {
        List<JsonObject> messages = new ArrayList<>();
        messages.add(userMessage("first question", "uuid-1"));
        messages.add(assistantMessage("working"));
        messages.add(toolResultUserMessage());
        messages.add(assistantMessage("done"));
        messages.add(userMessage("second question", null));

        List<HistoryPrompt> prompts = HistoryPrompt.fromMessages(messages);

        assertEquals(2, prompts.size());
        assertEquals(0, prompts.get(0).turn());
        assertEquals("uuid-1", prompts.get(0).id());
        assertEquals(1, prompts.get(1).turn());
        assertEquals("turn-1", prompts.get(1).id());
        assertEquals("second question", prompts.get(1).text());
    }

    @Test
    public void extractsTextFromRawBlocksWhenTopLevelContentIsAbsent() {
        JsonObject message = new JsonObject();
        message.addProperty("type", "user");
        JsonObject raw = new JsonObject();
        raw.addProperty("uuid", "uuid-9");
        JsonArray blocks = new JsonArray();
        JsonObject textBlock = new JsonObject();
        textBlock.addProperty("type", "text");
        textBlock.addProperty("text", "  block question  ");
        blocks.add(textBlock);
        raw.add("message", new JsonObject());
        raw.getAsJsonObject("message").add("content", blocks);
        message.add("raw", raw);

        List<HistoryPrompt> prompts = HistoryPrompt.fromMessages(List.of(message));

        assertEquals(1, prompts.size());
        assertEquals("uuid-9", prompts.get(0).id());
        assertEquals("block question", prompts.get(0).text());
    }

    @Test
    public void emptyAndNullInputsYieldEmptyDirectory() {
        assertTrue(HistoryPrompt.fromMessages(List.of()).isEmpty());
        assertTrue(HistoryPrompt.fromMessages(null).isEmpty());
    }
}
