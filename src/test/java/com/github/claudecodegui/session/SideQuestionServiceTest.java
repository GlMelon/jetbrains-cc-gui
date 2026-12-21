package com.github.claudecodegui.session;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link SideQuestionService} 契约:requestId/空白问题/provider 校验、失败路径必答
 * error(静默丢弃会让前端干等到超时)、重复 requestId 幂等、cancel 后不再应答成功。
 */
public class SideQuestionServiceTest {

    private static final class Harness {
        final ConcurrentLinkedQueue<String> dispatched = new ConcurrentLinkedQueue<>();
        final AtomicReference<String> runnerQuestion = new AtomicReference<>();
        final AtomicReference<SideQuestionService.ActiveQuestion> runnerHandle =
                new AtomicReference<>();
        final AtomicBoolean failWithTimeout = new AtomicBoolean(false);
        final AtomicBoolean failGeneric = new AtomicBoolean(false);
        final AtomicBoolean cancelledInRunner = new AtomicBoolean(false);
        final SideQuestionService service;

        Harness(String provider) {
            Supplier<String> fixed = () -> provider;
            service = new SideQuestionService(fixed, () -> "claude-sonatic-4", () -> "/work",
                    null, dispatched::add, (question, model, cwd, handle) -> {
                runnerQuestion.set(question);
                runnerHandle.set(handle);
                if (cancelledInRunner.get() && handle.isCancelled()) {
                    throw new SideQuestionService.CancelledException();
                }
                if (failWithTimeout.get()) {
                    throw new TimeoutException("fake timeout");
                }
                if (failGeneric.get()) {
                    throw new IllegalStateException("fake spawn failure");
                }
                return "{\"result\":\"the answer\"}";
            });
        }

        String awaitDispatch(long requestIdTimeoutMs) throws Exception {
            long deadline = System.currentTimeMillis() + requestIdTimeoutMs;
            while (System.currentTimeMillis() < deadline) {
                String payload = dispatched.poll();
                if (payload != null) return payload;
                Thread.sleep(10);
            }
            return dispatched.poll();
        }
    }

    private static String status(String payload) {
        return JsonParser.parseString(payload).getAsJsonObject().get("status").getAsString();
    }

    private static String field(String payload, String key) {
        JsonObject object = JsonParser.parseString(payload).getAsJsonObject();
        return object.has(key) ? object.get(key).getAsString() : null;
    }

    @Test
    public void blankQuestionIsAnsweredWithError() throws Exception {
        Harness harness = new Harness("claude");
        harness.service.ask("req-1", "   ");
        String payload = harness.awaitDispatch(2000);
        assertEquals("error", status(payload));
        assertEquals("side_question_empty", field(payload, "error"));
    }

    @Test
    public void invalidRequestIdIsDropped() throws Exception {
        Harness harness = new Harness("claude");
        harness.service.ask("bad id!", "question");
        assertNull(harness.awaitDispatch(200));
        harness.service.ask(null, "question");
        assertNull(harness.awaitDispatch(200));
    }

    @Test
    public void nonClaudeProviderIsAnsweredAsUnsupported() throws Exception {
        Harness harness = new Harness("codex");
        harness.service.ask("req-2", "question");
        String payload = harness.awaitDispatch(2000);
        assertEquals("error", status(payload));
        assertEquals("side_question_unsupported", field(payload, "error"));
    }

    @Test
    public void successDispatchesAnswer() throws Exception {
        Harness harness = new Harness("claude");
        harness.service.ask("req-3", "what is up");
        String payload = harness.awaitDispatch(2000);
        assertEquals("ok", status(payload));
        assertEquals("the answer", field(payload, "answer"));
        assertEquals("what is up", harness.runnerQuestion.get());
    }

    @Test
    public void runnerFailureIsAnsweredAsModelFailed() throws Exception {
        Harness harness = new Harness("claude");
        harness.failGeneric.set(true);
        harness.service.ask("req-4", "question");
        String payload = harness.awaitDispatch(2000);
        assertEquals("error", status(payload));
        assertEquals("side_question_model_failed", field(payload, "error"));
    }

    @Test
    public void runnerTimeoutIsAnsweredAsTimeout() throws Exception {
        Harness harness = new Harness("claude");
        harness.failWithTimeout.set(true);
        harness.service.ask("req-5", "question");
        String payload = harness.awaitDispatch(2000);
        assertEquals("error", status(payload));
        assertEquals("side_question_timeout", field(payload, "error"));
    }

    @Test
    public void duplicateRequestIdIsIgnoredAndFirstResultWins() throws Exception {
        Harness harness = new Harness("claude");
        harness.service.ask("req-6", "first");
        harness.service.ask("req-6", "second");
        String payload = harness.awaitDispatch(2000);
        assertEquals("the answer", field(payload, "answer"));
        assertNull(harness.awaitDispatch(200));
        assertEquals("first", harness.runnerQuestion.get());
    }

    @Test
    public void cancelBeforeRunnerStartsAnswerAsCancelled() throws Exception {
        Harness harness = new Harness("claude");
        harness.service.ask("req-7", "question");
        harness.service.cancel("req-7");
        harness.cancelledInRunner.set(true);
        String payload = harness.awaitDispatch(2000);
        assertEquals("error", status(payload));
        assertEquals("side_question_cancelled", field(payload, "error"));
    }

    @Test
    public void extractAnswerParsesResultFieldAndRejectsGarbage() {
        assertEquals("hi", SideQuestionService.extractAnswer("{\"result\":\"hi\"}"));
        try {
            SideQuestionService.extractAnswer("");
            throw new AssertionError("empty output must fail");
        } catch (IllegalStateException expected) {
            // 必答 error 由 ask 的 catch 统一落
        }
        try {
            SideQuestionService.extractAnswer("not json");
            throw new AssertionError("non-JSON output must fail");
        } catch (IllegalStateException expected) {
            // 同上
        }
        try {
            SideQuestionService.extractAnswer("{\"other\":1}");
            throw new AssertionError("missing result field must fail");
        } catch (IllegalStateException expected) {
            // 同上
        }
    }
}
