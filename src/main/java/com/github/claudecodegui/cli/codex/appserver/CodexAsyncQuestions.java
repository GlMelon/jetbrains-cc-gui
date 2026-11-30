package com.github.claudecodegui.cli.codex.appserver;

import com.github.claudecodegui.cli.common.CliConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * codex 异步问题(agentMessage + delivery=async + questions 数组,Codex 0.163+)的
 * 纯函数归一化与答案信封(移植上游 {@code codex-async-questions.js} 的语义,
 * 适配本地前端 {@code AskUserQuestionDialog} 的数据形状:问题以 {@code question}
 * 文本为应答键,值为字符串或字符串数组)。
 * <p>
 * 关键语义(与上游逐条对齐):
 * <ul>
 *   <li>异步问题不是 JSON-RPC 反向请求,而是 thread item——检测只看 item 字段;</li>
 *   <li>答案信封 {@code Answers to your questions (request: <itemId>):...} 以
 *       {@code turn/steer} 注入运行中的轮,itemId 前缀同时防止答案被解析为本地命令;</li>
 *   <li>用户关闭对话框 → 每题回 {@code No answer: ...} 兜底文本,告知 agent 不必等待;</li>
 *   <li>只有显式、类型正确、键全部匹配已知问题的答案才被接受,其余一律按关闭处理。</li>
 * </ul>
 * 本类无 I/O、无状态,全部静态方法,可直接单测。
 */
final class CodexAsyncQuestions {

    /** 关闭对话框时对每题回给 agent 的兜底文本(上游逐字对齐)。 */
    static final String DISMISSED_ANSWER_TEXT =
            "No answer: the user dismissed this question. Continue without waiting for it.";

    private CodexAsyncQuestions() {
    }

    /**
     * 是否异步问题 item:agentMessage + delivery=async + questions 数组中至少含一个
     * title 非空的问题(上游 {@code normalizeAsyncQuestions} 的判定收敛为布尔)。
     */
    static boolean isAsyncQuestionItem(@Nullable JsonObject item) {
        return item != null
                && CliConstants.CODEX_APPSERVER_ITEM_AGENT_MESSAGE.equals(asString(item, "type"))
                && CliConstants.CODEX_APPSERVER_AGENT_MESSAGE_DELIVERY_ASYNC.equals(asString(item, "delivery"))
                && !normalizeQuestions(item).isEmpty();
    }

    /**
     * 归一化为本地前端对话框形状:
     * {@code [{question: title, header: "", options: [{label, description: ""}], multiSelect: false}]},
     * 剔除 title 空白与非字符串选项(顺序保持上游 flatMap 的题序)。
     */
    static @NotNull JsonArray normalizeQuestions(@NotNull JsonObject item) {
        JsonArray normalized = new JsonArray();
        JsonArray rawQuestions = item.has("questions") && item.get("questions").isJsonArray()
                ? item.getAsJsonArray("questions") : null;
        if (rawQuestions == null) {
            return normalized;
        }
        for (var element : rawQuestions) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject rawQuestion = element.getAsJsonObject();
            String title = asString(rawQuestion, "title");
            if (title == null || title.isBlank()) {
                continue;
            }
            JsonObject question = new JsonObject();
            question.addProperty("question", title);
            question.addProperty("header", "");
            question.addProperty("multiSelect", false);
            JsonArray options = new JsonArray();
            JsonArray rawOptions = rawQuestion.has("options") && rawQuestion.get("options").isJsonArray()
                    ? rawQuestion.getAsJsonArray("options") : null;
            if (rawOptions != null) {
                Set<String> seenLabels = new LinkedHashSet<>();
                for (var optionElement : rawOptions) {
                    // 严格字符串(上游 typeof === 'string'):Gson 的 JsonPrimitive 含数字/布尔,
                    // getAsString() 会字符串化,必须 isString() 判定
                    if (!optionElement.isJsonPrimitive() || !optionElement.getAsJsonPrimitive().isString()) {
                        continue;
                    }
                    String label = optionElement.getAsString();
                    if (label == null || label.isBlank() || !seenLabels.add(label)) {
                        continue;
                    }
                    JsonObject option = new JsonObject();
                    option.addProperty("label", label);
                    option.addProperty("description", "");
                    options.add(option);
                }
            }
            question.add("options", options);
            normalized.add(question);
        }
        return normalized;
    }

    /**
     * 是否「用户关闭」应答:空对象(前端 onCancel 语义)。
     * null / 非对象一律按关闭处理(保守:不把畸形应答发给 agent)。
     */
    static boolean isDismissal(@Nullable JsonObject answers) {
        return answers == null || answers.size() == 0;
    }

    /**
     * 构造答案信封。仅接受:键全部为已知问题文本、每题值非空且元素均为非空字符串
     * (前端值形态 {@code string | string[]},统一按数组处理,多选用 ", " 连接)。
     * 任一题缺失 / 空答 / 类型不符 → null(调用方按关闭处理,不产生半截信封)。
     */
    static @Nullable String buildAnswerEnvelope(@NotNull JsonArray questions,
                                                @Nullable JsonObject answers,
                                                @Nullable String itemId) {
        if (answers == null || questions.size() == 0) {
            return null;
        }
        var replies = new String[questions.size()];
        for (int i = 0; i < questions.size(); i++) {
            String questionText = asString(questions.get(i).getAsJsonObject(), "question");
            if (questionText == null || !answers.has(questionText)) {
                return null;
            }
            var value = answers.get(questionText);
            var replyParts = new LinkedHashSet<String>();
            // 严格字符串(上游 typeof === 'string'):Gson 的 JsonPrimitive 含数字/布尔,
            // getAsString() 会字符串化,必须 isString() 判定
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                String text = value.getAsString();
                if (text == null || text.isBlank()) {
                    return null;
                }
                replyParts.add(text);
            } else if (value.isJsonArray()) {
                for (var part : value.getAsJsonArray()) {
                    if (!part.isJsonPrimitive() || !part.getAsJsonPrimitive().isString()) {
                        return null;
                    }
                    String text = part.getAsString();
                    if (text == null || text.isBlank()) {
                        return null;
                    }
                    replyParts.add(text);
                }
            } else {
                return null;
            }
            if (replyParts.isEmpty()) {
                return null;
            }
            replies[i] = String.join(", ", replyParts);
        }
        return answerEnvelope(questions, replies, itemId);
    }

    /** 关闭信封:每题回兜底文本,形状与答案信封一致(transcript 侧可配对)。 */
    static @NotNull String buildDismissalEnvelope(@NotNull JsonArray questions, @Nullable String itemId) {
        var replies = new String[questions.size()];
        for (int i = 0; i < replies.length; i++) {
            replies[i] = DISMISSED_ANSWER_TEXT;
        }
        return answerEnvelope(questions, replies, itemId);
    }

    /**
     * 信封本体(上游逐字对齐):每题「问题行 + 应答行」,题间空行;
     * {@code (request: <itemId>)} 后缀供 transcript 配对,并防止答案文本
     * (如 {@code /new})被解析为本地命令。
     */
    private static @NotNull String answerEnvelope(@NotNull JsonArray questions,
                                                  @NotNull String[] replies,
                                                  @Nullable String itemId) {
        StringBuilder sb = new StringBuilder("Answers to your questions");
        if (itemId != null && !itemId.isBlank()) {
            sb.append(" (request: ").append(itemId).append(")");
        }
        sb.append(":\n\n");
        for (int i = 0; i < questions.size(); i++) {
            if (i > 0) {
                sb.append("\n\n");
            }
            sb.append(asString(questions.get(i).getAsJsonObject(), "question"))
                    .append('\n')
                    .append(replies[i]);
        }
        return sb.toString();
    }

    private static @Nullable String asString(@NotNull JsonObject object, @NotNull String key) {
        if (!object.has(key) || object.get(key).isJsonNull() || !object.get(key).isJsonPrimitive()) {
            return null;
        }
        return object.get(key).getAsString();
    }
}
