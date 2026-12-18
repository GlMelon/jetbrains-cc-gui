package com.github.claudecodegui.handler.history;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Contract tests for the paged history list: request parsing defenses and the
 * pure slice payload builder shared by every provider.
 */
public class HistoryListPageSliceTest {

    private static final String ENHANCED_JSON = "{\"success\":true,\"total\":99,\"sessions\":["
            + "{\"sessionId\":\"s1\"},{\"sessionId\":\"s2\"},{\"sessionId\":\"s3\"},{\"sessionId\":\"s4\"},{\"sessionId\":\"s5\"}"
            + "],\"favorites\":{\"s1\":{\"favoritedAt\":123}},\"capabilities\":{\"canArchive\":true}}";

    @Test
    public void parseClampsMalformedAndOutOfRangeValues() {
        HistoryListPageRequest request = HistoryListPageRequest.parse(
                "{\"provider\":\"codex\",\"offset\":-7,\"pageSize\":99999}");
        assertEquals("codex", request.provider());
        assertEquals(0, request.offset());
        assertEquals(HistoryListPageRequest.MAX_PAGE_SIZE, request.pageSize());

        HistoryListPageRequest fallback = HistoryListPageRequest.parse("not json at all");
        assertNull(fallback.provider());
        assertEquals(0, fallback.offset());
        assertEquals(HistoryListPageRequest.DEFAULT_PAGE_SIZE, fallback.pageSize());

        assertEquals(0, HistoryListPageRequest.parse(null).offset());
    }

    @Test
    public void firstPageCarriesSessionsAndPageIndependentMetadata() {
        String payload = HistoryWorkflowService.buildPagePayload(
                "codex", ENHANCED_JSON, new HistoryListPageRequest("codex", 0, 3));
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();

        assertEquals("codex", root.get("provider").getAsString());
        assertEquals(0, root.get("offset").getAsInt());
        assertEquals(3, root.getAsJsonArray("sessions").size());
        assertEquals("s1", root.getAsJsonArray("sessions").get(0).getAsJsonObject().get("sessionId").getAsString());
        assertEquals(5, root.get("sessionCount").getAsInt());
        assertTrue(root.get("hasMore").getAsBoolean());
        assertTrue(root.get("success").getAsBoolean());
        assertTrue(root.has("favorites"));
        assertTrue(root.has("capabilities"));
    }

    @Test
    public void legacyTotalKeepsItsMessageCountMeaningOnEveryPage() {
        String firstPage = HistoryWorkflowService.buildPagePayload(
                "codex", ENHANCED_JSON, new HistoryListPageRequest("codex", 0, 3));
        JsonObject first = JsonParser.parseString(firstPage).getAsJsonObject();
        assertEquals(99, first.get("total").getAsInt());

        String lastPage = HistoryWorkflowService.buildPagePayload(
                "codex", ENHANCED_JSON, new HistoryListPageRequest("codex", 3, 3));
        JsonObject last = JsonParser.parseString(lastPage).getAsJsonObject();
        assertEquals(99, last.get("total").getAsInt());
    }

    @Test
    public void lastPageReportsHasMoreFalseAndSkipsMetadata() {
        String payload = HistoryWorkflowService.buildPagePayload(
                "codex", ENHANCED_JSON, new HistoryListPageRequest("codex", 3, 3));
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();

        assertEquals(2, root.getAsJsonArray("sessions").size());
        assertEquals("s4", root.getAsJsonArray("sessions").get(0).getAsJsonObject().get("sessionId").getAsString());
        assertEquals(5, root.get("sessionCount").getAsInt());
        assertFalse(root.get("hasMore").getAsBoolean());
        assertTrue(root.get("success").getAsBoolean());
        assertFalse(root.has("favorites"));
        assertFalse(root.has("capabilities"));
    }

    @Test
    public void offsetBeyondSessionCountYieldsAnEmptyTerminalPage() {
        String payload = HistoryWorkflowService.buildPagePayload(
                "codex", ENHANCED_JSON, new HistoryListPageRequest("codex", 50, 3));
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();

        assertEquals(0, root.getAsJsonArray("sessions").size());
        assertEquals(5, root.get("sessionCount").getAsInt());
        assertFalse(root.get("hasMore").getAsBoolean());
    }

    @Test
    public void emptySessionsJsonStaysASuccessfulTerminalPage() {
        String payload = HistoryWorkflowService.buildPagePayload(
                "claude", HistorySessionsJsonEnhancer.EMPTY_SESSIONS_JSON,
                new HistoryListPageRequest("claude", 0, 3));
        JsonObject root = JsonParser.parseString(payload).getAsJsonObject();

        assertEquals(0, root.getAsJsonArray("sessions").size());
        assertTrue(root.get("success").getAsBoolean());
        assertFalse(root.get("hasMore").getAsBoolean());
    }
}
