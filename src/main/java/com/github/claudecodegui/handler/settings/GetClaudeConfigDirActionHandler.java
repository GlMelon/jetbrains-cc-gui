package com.github.claudecodegui.handler.settings;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.util.ClaudeConfigDir;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.CompletableFuture;

/**
 * OCP typed handler:get_claude_config_dir → 回传插件侧 Claude 配置目录设置值。
 *
 * <p>后台线程读取 {@link ClaudeConfigDir#CONFIG_DIR_PROPERTY_KEY} 存储值(避免阻塞 CEF IO 线程)
 * → 经 {@code config.claude_config_dir} 事件回传原始设置串(未解析,空串表示未设置)。
 */
public final class GetClaudeConfigDirActionHandler implements FrontendActionHandler<String> {

    private static final Logger LOG = Logger.getInstance(GetClaudeConfigDirActionHandler.class);
    private static final Gson GSON = GsonHolder.GSON;

    @Override
    public UpstreamAction action() {
        return UpstreamAction.GET_CLAUDE_CONFIG_DIR;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();
        CompletableFuture.runAsync(() -> {
            String saved = PropertiesComponent.getInstance().getValue(ClaudeConfigDir.CONFIG_DIR_PROPERTY_KEY);
            sendPath(ctx, saved != null ? saved.trim() : "");
        }, AppExecutorUtil.getAppExecutorService()).exceptionally(ex -> {
            LOG.error("[GetClaudeConfigDirActionHandler] Failed to get Claude config dir: " + ex.getMessage(), ex);
            return null;
        });
    }

    static void sendPath(HandlerContext ctx, String path) {
        ApplicationManager.getApplication().invokeLater(() -> {
            JsonObject response = new JsonObject();
            response.addProperty("path", path);
            ctx.dispatchEvent(DownstreamEvent.CONFIG_CLAUDE_CONFIG_DIR.value(), GSON.toJson(response));
        });
    }
}
