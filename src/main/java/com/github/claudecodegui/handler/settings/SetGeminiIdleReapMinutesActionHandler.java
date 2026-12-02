package com.github.claudecodegui.handler.settings;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.settings.CodemossSettingsService;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 解析、clamp 到 {@code [0, 1440]}((0,1) 区间小数向上取整为 1)、持久化并回显
 * Gemini(Antigravity agy)空闲收割静默窗口。仅接受 JSON 数字原始值(严格类型检查,
 * 对齐权限对话框超时),其余保持默认值;非法输入回落默认而不是翻转已关闭的看门狗。
 * 对称 {@link GetGeminiIdleReapMinutesActionHandler}。
 */
public final class SetGeminiIdleReapMinutesActionHandler implements FrontendActionHandler<String> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.SET_GEMINI_IDLE_REAP_MINUTES;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();
        int minutes = CodemossSettingsService.DEFAULT_GEMINI_IDLE_REAP_MINUTES;
        try {
            JsonObject json = GsonHolder.GSON.fromJson(payload, JsonObject.class);
            if (json != null && json.has("geminiIdleReapMinutes")) {
                JsonElement element = json.get("geminiIdleReapMinutes");
                if (element != null && element.isJsonPrimitive()
                        && element.getAsJsonPrimitive().isNumber()) {
                    minutes = CodemossSettingsService.clampGeminiIdleReapMinutes(element.getAsDouble());
                }
            }
            // 设置服务取自 HandlerContext 注入(与其余 typed handler 一致),不直取全局单例。
            ctx.getSettingsService().setGeminiIdleReapMinutes(minutes);
        } catch (Exception e) {
            JsonObject error = new JsonObject();
            error.addProperty("error", "Failed to set the Gemini idle reap window: " + e.getMessage());
            ctx.dispatchEvent(DownstreamEvent.TOAST_ERROR.value(), GsonHolder.GSON.toJson(error));
            return;
        }
        JsonObject response = new JsonObject();
        response.addProperty("geminiIdleReapMinutes", minutes);
        ctx.dispatchEvent(DownstreamEvent.SETTING_GEMINI_IDLE_REAP_MINUTES.value(), GsonHolder.GSON.toJson(response));
    }
}
