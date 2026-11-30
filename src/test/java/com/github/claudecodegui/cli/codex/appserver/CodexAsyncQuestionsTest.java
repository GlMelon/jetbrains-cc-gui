package com.github.claudecodegui.cli.codex.appserver;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * CodexAsyncQuestions 纯函数单测:异步问题检测 / 归一化(本地前端对话框形状)/
 * 答案与关闭信封。语义逐条对齐上游 codex-async-questions.js。
 */
public class CodexAsyncQuestionsTest {

    private static JsonObject asyncQuestionItem() {
        return JsonParser.parseString("""
                {
                  "type": "agentMessage",
                  "delivery": "async",
                  "id": "item-1",
                  "text": "Which database should we use?",
                  "questions": [
                    {"title": "Which database?", "options": ["Postgres", "SQLite"]},
                    {"title": "Migrations?"}
                  ]
                }
                """).getAsJsonObject();
    }

    // ── isAsyncQuestionItem ───────────────────────────────────────────────────

    @Test
    public void asyncQuestionItemDetected() {
        assertTrue(CodexAsyncQuestions.isAsyncQuestionItem(asyncQuestionItem()));
    }

    @Test
    public void normalAgentMessageIsNotAQuestion() {
        JsonObject item = JsonParser.parseString("""
                {"type": "agentMessage", "delivery": "stream", "id": "i", "text": "hi"}
                """).getAsJsonObject();
        assertFalse(CodexAsyncQuestions.isAsyncQuestionItem(item));
        item.remove("delivery");
        assertFalse(CodexAsyncQuestions.isAsyncQuestionItem(item));
    }

    @Test
    public void questionsWithoutTitleAreNotQuestions() {
        JsonObject item = JsonParser.parseString("""
                {"type": "agentMessage", "delivery": "async", "questions": [{"title": "  "}]}
                """).getAsJsonObject();
        assertFalse(CodexAsyncQuestions.isAsyncQuestionItem(item));
        assertFalse(CodexAsyncQuestions.isAsyncQuestionItem(null));
    }

    // ── normalizeQuestions ────────────────────────────────────────────────────

    @Test
    public void normalizedToLocalDialogShape() {
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(asyncQuestionItem());
        assertEquals(2, questions.size());
        JsonObject first = questions.get(0).getAsJsonObject();
        assertEquals("Which database?", first.get("question").getAsString());
        assertEquals("", first.get("header").getAsString());
        assertEquals(false, first.get("multiSelect").getAsBoolean());
        JsonArray options = first.getAsJsonArray("options");
        assertEquals(2, options.size());
        assertEquals("Postgres", options.get(0).getAsJsonObject().get("label").getAsString());
        assertEquals("", options.get(0).getAsJsonObject().get("description").getAsString());
    }

    @Test
    public void normalizeFiltersBlankTitlesAndOptions() {
        JsonObject item = JsonParser.parseString("""
                {
                  "type": "agentMessage", "delivery": "async",
                  "questions": [
                    {"title": "Q1", "options": ["a", "  ", 42, "a"]},
                    {"noTitle": true},
                    "not-an-object"
                  ]
                }
                """).getAsJsonObject();
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(item);
        assertEquals(1, questions.size());
        assertEquals(1, questions.get(0).getAsJsonObject().getAsJsonArray("options").size());
    }

    // ── isDismissal ───────────────────────────────────────────────────────────

    @Test
    public void dismissalIsNullOrEmptyAnswers() {
        assertTrue(CodexAsyncQuestions.isDismissal(null));
        assertTrue(CodexAsyncQuestions.isDismissal(new JsonObject()));
        JsonObject answered = new JsonObject();
        answered.addProperty("Q", "yes");
        assertFalse(CodexAsyncQuestions.isDismissal(answered));
    }

    // ── buildAnswerEnvelope ───────────────────────────────────────────────────

    @Test
    public void answerEnvelopeForValidAnswers() {
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(asyncQuestionItem());
        JsonObject answers = JsonParser.parseString("""
                {"Which database?": "Postgres", "Migrations?": ["yes", "with down scripts"]}
                """).getAsJsonObject();
        String envelope = CodexAsyncQuestions.buildAnswerEnvelope(questions, answers, "item-1");
        assertEquals("""
                Answers to your questions (request: item-1):

                Which database?
                Postgres

                Migrations?
                yes, with down scripts""", envelope);
    }

    @Test
    public void answerEnvelopeWithoutItemIdHasNoRequestSuffix() {
        JsonObject item = JsonParser.parseString("""
                {"type": "agentMessage", "delivery": "async", "questions": [{"title": "Q"}]}
                """).getAsJsonObject();
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(item);
        JsonObject answers = new JsonObject();
        answers.addProperty("Q", "a");
        String envelope = CodexAsyncQuestions.buildAnswerEnvelope(questions, answers, null);
        assertTrue(envelope.startsWith("Answers to your questions:\n\nQ\na"));
    }

    @Test
    public void invalidAnswersProduceNullNotHalfEnvelope() {
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(asyncQuestionItem());
        // 未知键
        JsonObject unknownKey = new JsonObject();
        unknownKey.addProperty("Unrelated", "x");
        assertNull(CodexAsyncQuestions.buildAnswerEnvelope(questions, unknownKey, "i"));
        // 缺一题
        JsonObject partial = new JsonObject();
        partial.addProperty("Which database?", "Postgres");
        assertNull(CodexAsyncQuestions.buildAnswerEnvelope(questions, partial, "i"));
        // 空值
        JsonObject emptyValue = new JsonObject();
        emptyValue.addProperty("Which database?", "  ");
        assertNull(CodexAsyncQuestions.buildAnswerEnvelope(questions, emptyValue, "i"));
        // 非字符串数组元素
        JsonObject badElement = JsonParser.parseString("""
                {"Which database?": "Postgres", "Migrations?": [1]}
                """).getAsJsonObject();
        assertNull(CodexAsyncQuestions.buildAnswerEnvelope(questions, badElement, "i"));
        // 空对象按关闭语义调用方处理,build 返回 null 防误用
        assertNull(CodexAsyncQuestions.buildAnswerEnvelope(questions, new JsonObject(), "i"));
    }

    // ── buildDismissalEnvelope ────────────────────────────────────────────────

    @Test
    public void dismissalEnvelopePerQuestion() {
        JsonArray questions = CodexAsyncQuestions.normalizeQuestions(asyncQuestionItem());
        String envelope = CodexAsyncQuestions.buildDismissalEnvelope(questions, "item-9");
        assertEquals("""
                Answers to your questions (request: item-9):

                Which database?
                No answer: the user dismissed this question. Continue without waiting for it.

                Migrations?
                No answer: the user dismissed this question. Continue without waiting for it.""", envelope);
    }
}
