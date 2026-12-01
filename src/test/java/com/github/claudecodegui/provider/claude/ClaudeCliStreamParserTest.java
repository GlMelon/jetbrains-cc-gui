package com.github.claudecodegui.provider.claude;

import com.github.claudecodegui.cli.common.CliErrorFormatter;
import com.github.claudecodegui.provider.common.MessageCallback;
import com.github.claudecodegui.provider.common.CliResult;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ClaudeCliStreamParserTest {

    private static final String UNSUPPORTED_IMAGE_MESSAGE_KEY = "__I18N__:aiBridge.unsupportedImageVision";

    @Test
    public void assistantToolUseEmitsToolUseEvent() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"Read\",\"input\":{\"file_path\":\"README.md\"}}]}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
    }

    @Test
    public void textIsFlushedBeforeToolUseWhenTextBlockStopIsMissing() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                textDelta("**"),
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"server_tool_use\",\"name\":\"web_search\"}}}",
                callback, result, assistantContent, hadSendError, false);

        assertEquals(2, callback.events.size());
        assertEquals("content_delta", callback.events.get(0).type);
        assertEquals("**", callback.events.get(0).content);
        assertEquals("tool_use", callback.events.get(1).type);
        assertEquals("**", assistantContent.toString());
    }
    @Test
    public void streamedToolInputDeltasFinalizeAtContentBlockStopAndDeduplicateSnapshot() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tool-1\",\"name\":\"Edit\",\"input\":{}}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"file_\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"path\\\":\\\"A.java\\\"}\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\",\"index\":1}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"tool-1\",\"name\":\"Edit\",\"input\":{\"file_path\":\"A.java\"}}]}}",
                callback, result, assistantContent, hadSendError, false);

        List<String> toolUseEvents = callback.contentsOfType("tool_use");
        assertEquals(1, toolUseEvents.size());
        JsonObject toolUse = new Gson().fromJson(toolUseEvents.get(0), JsonObject.class);
        assertEquals("tool-1", toolUse.get("id").getAsString());
        assertEquals("Edit", toolUse.get("name").getAsString());
        assertEquals("A.java", toolUse.getAsJsonObject("input").get("file_path").getAsString());
    }

    @Test
    public void truncatedToolInputFinalizesWithEmptyInputAndDoesNotLeakToNextBlock() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tool-2\",\"name\":\"Edit\",\"input\":{}}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\",\"index\":2}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"index\":3,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tool-3\",\"name\":\"Read\",\"input\":{}}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"index\":3,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"file_path\\\":\\\"README.md\\\"}\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\",\"index\":3}}",
                callback, result, assistantContent, hadSendError, false);

        List<String> toolUseEvents = callback.contentsOfType("tool_use");
        assertEquals(2, toolUseEvents.size());
        JsonObject first = new Gson().fromJson(toolUseEvents.get(0), JsonObject.class);
        JsonObject second = new Gson().fromJson(toolUseEvents.get(1), JsonObject.class);
        assertEquals(0, first.getAsJsonObject("input").size());
        assertEquals("README.md", second.getAsJsonObject("input").get("file_path").getAsString());
    }

    @Test
    public void assistantMcpToolUsePreservesFullServerQualifiedName() {
        // CLI gateway/直连模式下 MCP 工具的 tool_use name 形如 mcp__server__tool,
        // 前端 McpToolBlock 依赖此完整名字做 parseMcpToolName 路由。parser 不得
        // 对 mcp__ 前缀做截断/过滤(回归防护:曾有人误加工具名白名单)。
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_1\",\"name\":\"mcp__dbx__dbx_list_connections\",\"input\":{}}]}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
        assertTrue(callback.events.get(0).content.contains("\"name\":\"mcp__dbx__dbx_list_connections\""));
    }

    @Test
    public void assistantSkillToolUseIsForwardedUntouched() {
        // CLI 2.1.23x+ skill 触发形态:tool_use name="Skill" + input{skill,args}。
        // parser 透传原块,前端 ContentBlockRenderer 再路由到 SkillBlock。此处锁定
        // parser 不对 name="Skill" 做特殊处理(历史遗留的 Skill 工具不应被吞)。
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_2\",\"name\":\"Skill\",\"input\":{\"skill\":\"playwright\",\"args\":\"open example.com\"}}]}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
        assertTrue(callback.events.get(0).content.contains("\"name\":\"Skill\""));
        assertTrue(callback.events.get(0).content.contains("\"skill\":\"playwright\""));
    }

    @Test
    public void assistantServerToolUseEmitsNormalizedToolUseEvent() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"server_tool_use\",\"id\":\"srv_1\",\"name\":\"web_search\",\"input\":{\"query\":\"mcp display\"}}]}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
        assertTrue(callback.events.get(0).content.contains("\"type\":\"tool_use\""));
        assertTrue(callback.events.get(0).content.contains("\"name\":\"web_search\""));
        assertTrue(callback.events.get(0).content.contains("\"id\":\"srv_1\""));
    }

    @Test
    public void assistantServerToolUseAddsFallbackIdAndInputWhenMissing() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"server_tool_use\",\"name\":\"web_search\"}]}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
        assertTrue(callback.events.get(0).content.contains("\"type\":\"tool_use\""));
        assertTrue(callback.events.get(0).content.contains("\"name\":\"web_search\""));
        assertTrue(callback.events.get(0).content.contains("\"id\":\"server_tool_"));
        assertTrue(callback.events.get(0).content.contains("\"input\":{\"source\":\"server_tool_use\"}"));
    }

    @Test
    public void streamServerToolUseStartEmitsNormalizedToolUseEvent() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String line = "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"server_tool_use\",\"name\":\"web_search\"}}}";

        parser.parseLine(line, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals("tool_use", callback.events.get(0).type);
        assertTrue(callback.events.get(0).content.contains("\"type\":\"tool_use\""));
        assertTrue(callback.events.get(0).content.contains("\"name\":\"web_search\""));
        assertTrue(callback.events.get(0).content.contains("\"input\":{\"source\":\"server_tool_use\"}"));
    }

    @Test
    public void repeatedServerToolUseFromStreamAndAssistantSnapshotEmitsOnce() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        String streamLine = "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"server_tool_use\",\"name\":\"web_search\"}}}";
        String snapshotLine = "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"server_tool_use\",\"name\":\"web_search\"}]}}";

        parser.parseLine(streamLine, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);
        parser.parseLine(snapshotLine, callback, new CliResult(), new StringBuilder(), new AtomicBoolean(false), false);

        assertEquals(1, callback.contentsOfType("tool_use").size());
    }

    @Test
    public void thinkingDeltaStillEmitsWhenSuppressFlagIsTrue() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();

        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"thinking\"}}}",
                callback,
                new CliResult(),
                new StringBuilder(),
                new AtomicBoolean(false),
                true
        );
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"plan\"}}}",
                callback,
                new CliResult(),
                new StringBuilder(),
                new AtomicBoolean(false),
                true
        );

        assertTrue(callback.events.stream().anyMatch(event -> "thinking".equals(event.type)));
        assertTrue(callback.events.stream().anyMatch(event -> "thinking_delta".equals(event.type) && "plan".equals(event.content)));
    }

    private static String textDelta(String text) {
        return "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":" + new Gson().toJson(text) + "}}}";
    }

    @Test
    public void toolTraceTextAroundServerToolUseEmitsThinkingDeltaNotContentDelta() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();

        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("**Built-in Tool: inspect_asset**\nInput:\n```json\n{}\n```\n*Executing on server...*"), callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\"}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"server_tool_use\",\"name\":\"inspect_asset\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("**Output:** inspected data"), callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\"}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("Final answer based on the tool result."), callback, result, assistantContent, new AtomicBoolean(false), false);

        assertEquals(List.of("**Built-in Tool: inspect_asset**\nInput:\n```json\n{}\n```\n*Executing on server...*", "**Output:** inspected data"), callback.contentsOfType("thinking_delta"));
        assertEquals(List.of("Final answer based on the tool result."), callback.contentsOfType("content_delta"));
        assertEquals("Final answer based on the tool result.", assistantContent.toString());
        assertFalse(callback.contentsOfType("content_delta").stream().anyMatch(text -> text.contains("Built-in Tool")));
    }

    @Test
    public void outputLabelWithoutToolContextRemainsContentDelta() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        StringBuilder assistantContent = new StringBuilder();

        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, new CliResult(), assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("Output: final answer"), callback, new CliResult(), assistantContent, new AtomicBoolean(false), false);

        assertEquals(List.of("Output: final answer"), callback.contentsOfType("content_delta"));
        assertTrue(callback.contentsOfType("thinking_delta").isEmpty());
        assertEquals("Output: final answer", assistantContent.toString());
    }

    @Test
    public void markdownBoldTextStreamsAsContentWithoutWaitingForBlockStop() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        StringBuilder assistantContent = new StringBuilder();

        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, new CliResult(), assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("**Summary:** normal answer"), callback, new CliResult(), assistantContent, new AtomicBoolean(false), false);

        assertEquals(List.of("**Summary:** normal answer"), callback.contentsOfType("content_delta"));
        assertTrue(callback.contentsOfType("thinking_delta").isEmpty());
        assertEquals("**Summary:** normal answer", assistantContent.toString());
    }

    @Test
    public void outputLabelAfterToolTraceBlockCanStillBeFinalContent() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();

        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("Built-in Tool: inspect_asset\nExecuting on server"), callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\"}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"server_tool_use\",\"name\":\"inspect_asset\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("Output: internal result"), callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_stop\"}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}", callback, result, assistantContent, new AtomicBoolean(false), false);
        parser.parseLine(textDelta("Output: final user-facing answer"), callback, result, assistantContent, new AtomicBoolean(false), false);

        assertEquals(List.of("Built-in Tool: inspect_asset\nExecuting on server", "Output: internal result"), callback.contentsOfType("thinking_delta"));
        assertEquals(List.of("Output: final user-facing answer"), callback.contentsOfType("content_delta"));
        assertEquals("Output: final user-facing answer", assistantContent.toString());
    }

    @Test
    public void errorResultDoesNotEmitAssistantContentAndMarksFailure() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();

        String line = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true," + "\"api_error_status\":429," + "\"result\":\"API Error: Request rejected (429) · [1308][已达到 5 小时的使用上限。]\"}";

        parser.parseLine(line, callback, result, assistantContent, new AtomicBoolean(false), false);

        assertTrue(callback.contentsOfType("content").isEmpty());
        assertEquals("", assistantContent.toString());
        assertFalse(result.success);
        assertEquals(CliErrorFormatter.formatError("Claude", "API Error: Request rejected (429) · [1308][已达到 5 小时的使用上限。]"), result.error);
    }

    @Test
    public void imageToolResultFollowedByApiErrorReportsUnsupportedVision() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_1\",\"name\":\"Read\",\"input\":{\"file_path\":\"C:/tmp/image.png\"}}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"user\",\"message\":{\"content\":[{\"tool_use_id\":\"call_1\",\"type\":\"tool_result\",\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"data\":\"abc\"},\"type\":\"image/png\"}]}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true,\"api_error_status\":404,\"result\":\"There's an issue with the selected model (mimo-v2.5-pro). It may not exist or you may not have access to it.\"}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );

        assertFalse(result.success);
        assertTrue(result.error.contains(UNSUPPORTED_IMAGE_MESSAGE_KEY));
        assertTrue(result.error.contains("mimo-v2.5-pro"));
    }

    @Test
    public void imageToolResultWithoutAnyAssistantOutputReportsUnsupportedVision() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_1\",\"name\":\"Read\",\"input\":{\"file_path\":\"C:/tmp/image.png\"}}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"user\",\"message\":{\"content\":[{\"tool_use_id\":\"call_1\",\"type\":\"tool_result\",\"content\":[{\"type\":\"image/png\",\"source\":{\"type\":\"base64\",\"data\":\"abc\"}}]}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"\"}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );

        assertFalse(result.success);
        assertTrue(result.error.contains(UNSUPPORTED_IMAGE_MESSAGE_KEY));
        assertTrue(result.error.contains("finished without any readable image-analysis output"));
        assertEquals("", assistantContent.toString());
    }

    @Test
    public void imageToolResultWithAssistantOutputDoesNotReportUnsupportedVision() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_1\",\"name\":\"Read\",\"input\":{\"file_path\":\"C:/tmp/image.png\"}}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"user\",\"message\":{\"content\":[{\"tool_use_id\":\"call_1\",\"type\":\"tool_result\",\"content\":[{\"type\":\"image/png\",\"source\":{\"type\":\"base64\",\"data\":\"abc\"}}]}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                textDelta("我看到了图片中的地图和路线说明。"),
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"\"}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );

        assertTrue(result.success);
        assertEquals("我看到了图片中的地图和路线说明。", result.finalResult);
    }

    @Test
    public void imageToolResultFollowedOnlyByMetaPlanningTextStillReportsUnsupportedVision() {
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"tool_use\",\"id\":\"call_1\",\"name\":\"Read\",\"input\":{\"file_path\":\"C:/tmp/image.png\"}}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"user\",\"message\":{\"content\":[{\"tool_use_id\":\"call_1\",\"type\":\"tool_result\",\"content\":[{\"type\":\"image/png\",\"source\":{\"type\":\"base64\",\"data\":\"abc\"}}]}]}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_start\",\"content_block\":{\"type\":\"text\"}}}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                textDelta("The user wants me to read an image file and answer based on its content. Let me use the Read tool to inspect the image."),
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );
        parser.parseLine(
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"\"}",
                callback,
                result,
                assistantContent,
                hadSendError,
                false
        );

        assertFalse(result.success);
        assertTrue(result.error.contains(UNSUPPORTED_IMAGE_MESSAGE_KEY));
    }

    @Test
    public void assistantSnapshotTextFoldsIntoContentWhenNoTextDeltaStreamed() {
        // 中转只流 thinking 增量、正文只在 assistant snapshot:text delta 从未流过,
        // snapshot 是唯一来源,必须折入正文(上游 c3c4a68e9)。
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(
                "{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"let me think\"}}}",
                callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"The answer is 42.\"}]}}",
                callback, result, assistantContent, hadSendError, false);

        assertEquals("The answer is 42.", assistantContent.toString());
        assertEquals(List.of("The answer is 42."), callback.contentsOfType("content"));
        assertTrue(callback.events.stream().noneMatch(event -> "content_delta".equals(event.type)));
    }

    @Test
    public void repeatedAssistantSnapshotTextFoldsOnlyOnce() {
        // snapshot 可能连续到达多条(逐 turn/修正),折叠只发生一次,不重复下发。
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);
        String snapshotLine =
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"answer\"}]}}";

        parser.parseLine(snapshotLine, callback, result, assistantContent, hadSendError, false);
        parser.parseLine(snapshotLine, callback, result, assistantContent, hadSendError, false);

        assertEquals("answer", assistantContent.toString());
        assertEquals(1, callback.contentsOfType("content").size());
    }

    @Test
    public void assistantSnapshotTextIsSkippedAfterTextDeltasStreamed() {
        // 正文已通过增量流过时,snapshot 的 text 块跳过,避免重复。
        ClaudeCliStreamParser parser = new ClaudeCliStreamParser(new Gson());
        RecordingCallback callback = new RecordingCallback();
        CliResult result = new CliResult();
        StringBuilder assistantContent = new StringBuilder();
        AtomicBoolean hadSendError = new AtomicBoolean(false);

        parser.parseLine(textDelta("streamed "), callback, result, assistantContent, hadSendError, false);
        parser.parseLine(
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"snapshot answer\"}]}}",
                callback, result, assistantContent, hadSendError, false);

        assertEquals("streamed ", assistantContent.toString());
        assertTrue(callback.contentsOfType("content").isEmpty());
    }

    private static class RecordingCallback implements MessageCallback {
        private final List<Event> events = new ArrayList<>();

        @Override
        public void onMessage(String type, String content) {
            events.add(new Event(type, content));
        }

        @Override
        public void onError(String error) {
        }

        @Override
        public void onComplete(CliResult result) {
        }

        private List<String> contentsOfType(String type) {
            return events.stream().filter(event -> type.equals(event.type)).map(Event::content).toList();
        }
    }

    private record Event(String type, String content) {
    }
}
