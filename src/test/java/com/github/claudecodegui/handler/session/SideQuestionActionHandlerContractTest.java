package com.github.claudecodegui.handler.session;

import com.github.claudecodegui.protocol.payload.SideQuestionRequestPayloadField;
import com.github.claudecodegui.protocol.payload.SideQuestionResultPayloadField;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * /btw 侧问契约:wire 必填字段、provider 归一(前端不上送 provider/model)、
 * 失败路径必答 error、cancel 走确定性进程树终止(总则六)。
 */
public class SideQuestionActionHandlerContractTest {

    @Test
    public void wireSchemaKeepsQuestionAndRequestIdRequiredAndAnswerOrErrorOptional() {
        assertFalse(SideQuestionRequestPayloadField.REQUEST_ID.optional());
        assertFalse(SideQuestionRequestPayloadField.QUESTION.optional());

        assertFalse(SideQuestionResultPayloadField.REQUEST_ID.optional());
        assertFalse(SideQuestionResultPayloadField.STATUS.optional());
        assertTrue(SideQuestionResultPayloadField.ANSWER.optional());
        assertTrue(SideQuestionResultPayloadField.ERROR.optional());
        assertEquals(4, SideQuestionResultPayloadField.values().length);
    }

    private static String source(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    @Test
    public void serviceRoutesByCurrentProviderAndAlwaysAnswersErrors() throws Exception {
        String source = source("src/main/java/com/github/claudecodegui/session/SideQuestionService.java");

        // provider 归一:当前会话路由,前端不上送 provider/model(与 steer 同约定)
        assertTrue(source.contains("ProviderType.CLAUDE.value().equals(currentProvider.get())"));
        // requestId 形约束(与 history.directory.result 同源)
        assertTrue(source.contains("[a-zA-Z0-9_-]{1,100}"));
        // 失败路径必答
        assertTrue(source.contains("dispatchError(requestId, \"side_question_empty\")"));
        assertTrue(source.contains("dispatchError(requestId, \"side_question_unsupported\")"));
        assertTrue(source.contains("errorCodeFor(e)"));
        // 确定性进程树终止(cancel + 超时两处)
        assertTrue(source.contains("PlatformUtils.terminateProcess(process)"));
        // stdin 投递并关闭(防子进程阻塞读)
        assertTrue(source.contains("process.getOutputStream()"));
        // stdout drain 守护线程(防管道满阻塞)
        assertTrue(source.contains("side-question-drain"));
    }

    @Test
    public void handlerDelegatesBothActionsThroughOneTypedHandler() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/session/SideQuestionActionHandler.java");

        assertTrue(source.contains("UpstreamAction.CANCEL_SIDE_QUESTION"));
        assertTrue(source.contains("handlers.handleCancelSideQuestion(payload)"));
        assertTrue(source.contains("handlers.handleAskSideQuestion(payload)"));
    }

    @Test
    public void sessionHandlersWireTheServiceWithBackendOwnedContext() throws Exception {
        String source = source(
                "src/main/java/com/github/claudecodegui/handler/session/SessionActionHandlers.java");

        assertTrue(source.contains("new com.github.claudecodegui.session.SideQuestionService("));
        assertTrue(source.contains("context::getCurrentProvider"));
        assertTrue(source.contains("context::getCurrentModel"));
        assertTrue(source.contains("DownstreamEvent.SIDE_QUESTION_RESULT.value()"));
        // 无活动会话也必答(防空跑)
        assertTrue(source.contains("side_question_no_session"));
    }
}
