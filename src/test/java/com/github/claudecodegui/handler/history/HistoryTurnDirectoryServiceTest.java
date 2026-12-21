package com.github.claudecodegui.handler.history;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * {@link HistoryTurnDirectoryService} 切片语义:seek 一轮 = {@code [turn, turn+1)}
 * 区间(含该轮全部工具往返),轮号漂移必须抛错由 handler 应答 failure。
 */
public class HistoryTurnDirectoryServiceTest {

    private static JsonObject userMessage(String content, String uuid) {
        JsonObject message = new JsonObject();
        message.addProperty("type", "user");
        message.addProperty("content", content);
        JsonObject raw = new JsonObject();
        if (uuid != null) {
            raw.addProperty("uuid", uuid);
        }
        message.add("raw", raw);
        return message;
    }

    private static JsonObject assistantMessage(String content) {
        JsonObject message = new JsonObject();
        message.addProperty("type", "assistant");
        message.addProperty("content", content);
        return message;
    }

    /** 三轮会话:第 1 轮带一次工具往返(user → assistant → tool_result user → assistant)。 */
    private static List<JsonObject> threeTurnConversation() {
        List<JsonObject> messages = new ArrayList<>();
        messages.add(userMessage("turn zero question", "uuid-0"));
        messages.add(assistantMessage("let me check"));
        JsonObject toolResult = new JsonObject();
        toolResult.addProperty("type", "user");
        toolResult.addProperty("content", "[Tool: result]");
        JsonObject raw = new JsonObject();
        JsonArray blocks = new JsonArray();
        JsonObject block = new JsonObject();
        block.addProperty("type", "tool_result");
        block.addProperty("tool_use_id", "tool-1");
        blocks.add(block);
        raw.add("content", blocks);
        toolResult.add("raw", raw);
        messages.add(toolResult);
        messages.add(assistantMessage("turn zero answer"));
        messages.add(userMessage("turn one question", "uuid-1"));
        messages.add(assistantMessage("turn one answer"));
        messages.add(userMessage("turn two question", "uuid-2"));
        messages.add(assistantMessage("turn two answer"));
        return messages;
    }

    private static List<String> contents(String messagesJson) {
        List<String> contents = new ArrayList<>();
        for (var element : JsonParser.parseString(messagesJson).getAsJsonArray()) {
            contents.add(element.getAsJsonObject().get("content").getAsString());
        }
        return contents;
    }

    @Test
    public void indexCoversEveryHumanTurnInOrder() {
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> threeTurnConversation());

        List<HistoryPrompt> prompts = service.readIndex("claude", "session-1", "/work");

        assertEquals(3, prompts.size());
        assertEquals("turn zero question", prompts.get(0).text());
        assertEquals("uuid-1", prompts.get(1).id());
        assertEquals(2, prompts.get(2).turn());
    }

    @Test
    public void seekTakesTheWholeRoundTripWithoutTouchingNeighbours() {
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> threeTurnConversation());

        String json = service.readTurnJson("claude", "session-1", "/work", 1);

        List<String> contents = contents(json);
        assertEquals(List.of("turn one question", "turn one answer"), contents);
    }

    @Test
    public void seekOfFirstTurnKeepsItsToolRoundTripTogether() {
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> threeTurnConversation());

        String json = service.readTurnJson("claude", "session-1", "/work", 0);

        List<String> contents = contents(json);
        assertEquals(4, contents.size());
        assertEquals("turn zero question", contents.get(0));
        assertTrue(contents.contains("[Tool: result]"));
    }

    @Test
    public void seekOfLastTurnRunsToTheEnd() {
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> threeTurnConversation());

        List<String> contents = contents(
                service.readTurnJson("claude", "session-1", "/work", 2));

        assertEquals(2, contents.size());
        assertEquals("turn two question", contents.get(0));
    }

    @Test
    public void driftedTurnNumberFailsLoudlyInsteadOfGuessing() {
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> threeTurnConversation());

        try {
            service.readTurnJson("claude", "session-1", "/work", 9);
            fail("expected IllegalStateException for out-of-range turn");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("turn 9"));
        }
    }

    @Test
    public void readerReceivesTheRoutedProviderSessionAndCwd() {
        AtomicReference<String> seenProvider = new AtomicReference<>();
        HistoryTurnDirectoryService service = new HistoryTurnDirectoryService(
                (provider, sessionId, cwd) -> {
                    seenProvider.set(provider + "|" + sessionId + "|" + cwd);
                    return List.of();
                });

        assertTrue(service.readIndex("kimi", "session-2", "/other").isEmpty());
        assertEquals("kimi|session-2|/other", seenProvider.get());
    }
}
