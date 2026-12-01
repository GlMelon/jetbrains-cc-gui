package com.github.claudecodegui.handler.settings;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.settings.CodemossSettingsService;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonObject;

/**
 * 读取 Gemini(Antigravity agy)空闲收割静默窗口设置,经
 * {@code setting.gemini_idle_reap_minutes} 下发当前值(分钟,0 = 关闭自动收割)。
 * 对称 {@link com.github.claudecodegui.handler.settings.SetClaudeConfigDirActionHandler} 的
 * settings 读写面;上游 4913f3a5e 的字符串派发在本地按总则二 typed 化。
 */
public final class GetGeminiIdleReapMinutesActionHandler implements FrontendActionHandler<String> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.GET_GEMINI_IDLE_REAP_MINUTES;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();
        JsonObject response = new JsonObject();
        response.addProperty("geminiIdleReapMinutes",
                CodemossSettingsService.getInstance().getGeminiIdleReapMinutes());
        ctx.dispatchEvent(DownstreamEvent.SETTING_GEMINI_IDLE_REAP_MINUTES.value(), GsonHolder.GSON.toJson(response));
    }
}
