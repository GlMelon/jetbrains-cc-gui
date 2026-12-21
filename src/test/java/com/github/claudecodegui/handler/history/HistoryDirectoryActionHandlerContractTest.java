package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.protocol.payload.HistoryDirectoryRequestPayloadField;
import com.github.claudecodegui.protocol.payload.HistoryDirectoryResultPayloadField;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 提问目录 handler 契约:wire 必填字段、异步读盘 + EDT 派发、会话身份校验、
 * 失败必须应答 error(不允许静默丢弃让前端干等超时)。
 */
public class HistoryDirectoryActionHandlerContractTest {

    @Test
    public void wireSchemaRequiresRequestIdAndSessionIdButKeepsTurnOptional() {
        assertFalse(HistoryDirectoryRequestPayloadField.REQUEST_ID.optional());
        assertFalse(HistoryDirectoryRequestPayloadField.SESSION_ID.optional());
        assertTrue(HistoryDirectoryRequestPayloadField.TURN.optional());

        assertFalse(HistoryDirectoryResultPayloadField.REQUEST_ID.optional());
        assertFalse(HistoryDirectoryResultPayloadField.SESSION_ID.optional());
        assertTrue(HistoryDirectoryResultPayloadField.PROMPTS.optional());
        assertTrue(HistoryDirectoryResultPayloadField.MESSAGES.optional());
        assertTrue(HistoryDirectoryResultPayloadField.ERROR.optional());
    }

    private static String source(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    @Test
    public void indexHandlerRunsAsyncOnIdeExecutorAndValidatesSessionIdentity() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/history/LoadTurnDirectoryActionHandler.java");

        assertTrue(source.contains("AppExecutorUtil.getAppExecutorService()"));
        assertTrue(source.contains("ApplicationManager.getApplication().invokeLater"));
        assertTrue(source.contains("LoadCodexHistoryPageActionHandler.isCurrentSession"));
        assertTrue(source.contains("sessionId is required"));
        assertTrue(source.contains("new HistoryTurnDirectoryService()"));
        assertTrue(source.contains(".readIndex("));
    }

    @Test
    public void seekHandlerValidatesTurnAndAnswersEveryFailurePath() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/history/LoadHistoryTurnActionHandler.java");

        assertTrue(source.contains("turn is required and must be non-negative"));
        assertTrue(source.contains("LoadCodexHistoryPageActionHandler.isCurrentSession"));
        assertTrue(source.contains("new HistoryTurnDirectoryService()"));
        assertTrue(source.contains(".readTurnJson("));
    }

    @Test
    public void dispatcherAlwaysAnswersErrorsAndNeverLeavesTheFrontendWaiting() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/history/HistoryDirectoryResultDispatcher.java");

        assertTrue(source.contains("dispatchError"));
        assertTrue(source.contains("unknown error"));
        assertTrue(source.contains("HISTORY_DIRECTORY_RESULT"));
    }

    @Test
    public void serviceUsesTheSharedSlicerForSeekSlices() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/history/HistoryTurnDirectoryService.java");

        assertTrue(source.contains("SessionHistoryPageSlicer.slice"));
        assertTrue(source.contains("MessageJsonConverter.convertMessagesToJson"));
    }
}
