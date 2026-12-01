package com.github.claudecodegui.handler.hooks;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.hooks.ClaudeHookToggleService;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;

/**
 * 启停单个 Claude hook(toggle_hook):请求透传给 {@link ClaudeHookToggleService}
 * (修订守卫 / 共享文件确认 / 可逆状态库),结果经 {@code HOOK_TOGGLE_RESULT}
 * 回传(含 requestId 关联)。低频用户操作,服务按需构造。
 */
public class ToggleHookActionHandler implements FrontendActionHandler<String> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.TOGGLE_HOOK;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext handlerContext = context.handlerContext();
        JsonObject request;
        try {
            request = JsonParser.parseString(payload == null || payload.isBlank() ? "{}" : payload)
                    .getAsJsonObject();
        } catch (Exception e) {
            dispatchFailure(handlerContext, null, "INVALID_REQUEST");
            return;
        }
        String projectRoot = GetHooksActionHandler.projectRoot(handlerContext);
        java.util.concurrent.CompletableFuture
                .supplyAsync(() -> new ClaudeHookToggleService(
                        GetHooksActionHandler.userHome(), GetHooksActionHandler.claudeDir())
                        .toggle(projectRoot, request),
                        AppExecutorUtil.getAppExecutorService())
                .whenComplete((result, error) -> ApplicationManager.getApplication().invokeLater(() -> {
                    JsonObject resolved = error != null ? failureWith(request, "HOOK_TOGGLE_FAILED") : result;
                    handlerContext.dispatchEvent(
                            DownstreamEvent.HOOK_TOGGLE_RESULT.value(),
                            GsonHolder.GSON.toJson(resolved));
                }));
    }

    private static JsonObject failureWith(JsonObject request, String code) {
        JsonObject failure = new JsonObject();
        failure.addProperty("success", false);
        failure.addProperty("errorCode", code);
        if (request != null && request.has("requestId") && request.get("requestId").isJsonPrimitive()) {
            failure.addProperty("requestId", request.get("requestId").getAsString());
        }
        return failure;
    }

    private static void dispatchFailure(HandlerContext handlerContext, JsonObject request, String code) {
        handlerContext.dispatchEvent(DownstreamEvent.HOOK_TOGGLE_RESULT.value(),
                GsonHolder.GSON.toJson(failureWith(request, code)));
    }
}
