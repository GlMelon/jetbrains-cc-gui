package com.github.claudecodegui.handler.provider.gemini;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.provider.gemini.GeminiPlanUsageService;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * OCP typed handler: Antigravity 额度快照请求（上游 GeminiPlanUsageHandler 的
 * typed 架构等价移植，AGENTS.md §2）。
 *
 * <p>异步读取账号级额度快照（{@link GeminiPlanUsageService} 内置缓存与去重），
 * 经单一 {@code gemini.plan_usage} 事件回传请求方页面。失败时回传
 * {@code status=unavailable} 而不是让前端面板悬挂。
 */
public final class GetGeminiPlanUsageActionHandler implements FrontendActionHandler<String> {

    private static final Logger LOG = Logger.getInstance(GetGeminiPlanUsageActionHandler.class);
    private static final Gson GSON = new Gson();

    private final Supplier<CompletableFuture<JsonObject>> fetchQuota;

    public GetGeminiPlanUsageActionHandler() {
        this(GeminiPlanUsageService::requestPlanUsage);
    }

    GetGeminiPlanUsageActionHandler(Supplier<CompletableFuture<JsonObject>> fetchQuota) {
        this.fetchQuota = fetchQuota;
    }

    @Override
    public UpstreamAction action() {
        return UpstreamAction.GET_GEMINI_PLAN_USAGE;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();
        this.fetchQuota.get()
                .thenAccept(quota -> sendPayload(ctx, quota))
                .exceptionally(e -> {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    LOG.warn("[GetGeminiPlanUsageActionHandler] Quota query failed: " + cause.getMessage());
                    sendPayload(ctx, unavailable());
                    return null;
                });
    }

    private static JsonObject unavailable() {
        JsonObject quota = new JsonObject();
        quota.addProperty("status", "unavailable");
        quota.addProperty("reasonCode", "query_failed");
        return quota;
    }

    private void sendPayload(HandlerContext ctx, JsonObject quota) {
        ctx.dispatchEvent(DownstreamEvent.GEMINI_PLAN_USAGE.value(), GSON.toJson(quota));
    }
}
