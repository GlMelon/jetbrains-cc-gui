package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.cli.CliSessionTitleService;
import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.CompletableFuture;

/**
 * OCP typed handler:regenerate_title → 从会话原生记录收集对话文本,重跑 AI 标题生成
 * (上游 on-demand session title regeneration 的本地等价)。
 *
 * <p>payload:{@code {sessionId, provider}}。对话文本由后端经
 * {@link HistoryProviderRegistry}(全 provider 原生 transcript 读取)收集——前端零
 * 对话数据参与,历史列表项(会话未打开)同样可用;收集失败降级 toast,不误写标题。
 *
 * <p>生成由 {@link CliSessionTitleService#regenerateTitle} 承担(显式动作:不受首轮 /
 * 全局开关 / 原生标题 provider 门控);结果经既有 {@code SESSION_TITLE} 事件回传,
 * 打开的同 id 会话标签页与历史列表标题同步更新(前端消费端零改动)。
 */
public final class RegenerateTitleActionHandler implements FrontendActionHandler<String> {

    private static final Logger LOG = Logger.getInstance(RegenerateTitleActionHandler.class);
    private static final Gson GSON = GsonHolder.GSON;

    /** 对话文本收集上限(字符)。脚本侧再做 1000 code point 尾部截断,这里防超长会话全量拼接。 */
    static final int MAX_COLLECTED_CONVERSATION_CHARS = 8000;

    private final CliSessionTitleService titleService;

    public RegenerateTitleActionHandler() {
        this(new CliSessionTitleService());
    }

    RegenerateTitleActionHandler(CliSessionTitleService titleService) {
        this.titleService = titleService;
    }

    @Override
    public UpstreamAction action() {
        return UpstreamAction.REGENERATE_TITLE;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();
        String sessionId;
        String provider;
        try {
            JsonObject request = GSON.fromJson(payload, JsonObject.class);
            sessionId = request != null && request.has("sessionId") && !request.get("sessionId").isJsonNull()
                    ? request.get("sessionId").getAsString() : null;
            provider = request != null && request.has("provider") && !request.get("provider").isJsonNull()
                    ? request.get("provider").getAsString() : null;
        } catch (Exception e) {
            sendError(ctx, "解析重生成请求失败: " + e.getMessage());
            return;
        }
        if (sessionId == null || sessionId.isBlank()) {
            sendError(ctx, "缺少 sessionId,无法重新生成标题");
            return;
        }
        if (provider == null || provider.isBlank()) {
            sendError(ctx, "缺少 provider,无法定位会话记录");
            return;
        }

        CompletableFuture.runAsync(() -> {
            String conversationText;
            try {
                conversationText = collectConversationText(ctx, sessionId, provider);
            } catch (Exception e) {
                LOG.warn("[RegenerateTitle] Failed to collect conversation for " + sessionId + ": " + e.getMessage());
                sendError(ctx, "读取会话记录失败,无法重新生成标题");
                return;
            }
            if (conversationText == null || conversationText.isBlank()) {
                sendError(ctx, "会话记录为空或不可读,无法重新生成标题");
                return;
            }
            String cwd = ctx.getProject() != null ? ctx.getProject().getBasePath() : null;
            titleService.regenerateTitle(provider, sessionId, cwd, conversationText,
                    (generatedSessionId, title) -> dispatchTitle(ctx, generatedSessionId, title));
        }, AppExecutorUtil.getAppExecutorService()).exceptionally(ex -> {
            LOG.error("[RegenerateTitle] Unexpected error: " + ex.getMessage(), ex);
            return null;
        });
    }

    /**
     * 从 provider 原生记录收集用户侧对话文本。经 {@link HistoryProviderAdapter#loadMessages}
     * 取前端兼容消息({@code type=user, content=文本}),按序拼接用户文本,超限时保留尾部。
     */
    private String collectConversationText(HandlerContext ctx, String sessionId, String provider) {
        HistoryProviderRegistry registry = HistoryProviderRegistry.createDefault(ctx);
        HistoryProviderAdapter adapter = registry.adapter(provider);
        Project project = ctx.getProject();
        String projectPath = project != null ? project.getBasePath() : null;
        HistoryMessageBatch batch = adapter.loadMessages(
                sessionId, projectPath, new HistoryMessageReadPolicy(0, 0));
        StringBuilder collected = new StringBuilder();
        for (JsonObject message : batch.messages()) {
            if (message == null || !message.has("type") || !message.has("content")) {
                continue;
            }
            if (!"user".equals(message.get("type").getAsString())) {
                continue;
            }
            String text = message.get("content").isJsonPrimitive()
                    ? message.get("content").getAsString() : null;
            if (text == null || text.isBlank()) {
                continue;
            }
            if (collected.length() > 0) {
                collected.append('\n');
            }
            collected.append(text.trim());
            if (collected.length() >= MAX_COLLECTED_CONVERSATION_CHARS) {
                break;
            }
        }
        if (collected.length() > MAX_COLLECTED_CONVERSATION_CHARS) {
            // 保留尾部:标题输入语义与脚本侧 code point 尾部截断一致。
            collected.delete(0, collected.length() - MAX_COLLECTED_CONVERSATION_CHARS);
        }
        return collected.toString();
    }

    private static void dispatchTitle(HandlerContext ctx, String sessionId, String title) {
        JsonObject payload = new JsonObject();
        payload.addProperty("sessionId", sessionId);
        payload.addProperty("title", title);
        ctx.dispatchEvent(DownstreamEvent.SESSION_TITLE.value(), GSON.toJson(payload));
    }

    private static void sendError(HandlerContext ctx, String message) {
        ApplicationManager.getApplication().invokeLater(() ->
            ctx.dispatchEvent(DownstreamEvent.TOAST_ERROR.value(), message)
        );
    }
}
