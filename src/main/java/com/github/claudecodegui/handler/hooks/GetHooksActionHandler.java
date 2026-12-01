package com.github.claudecodegui.handler.hooks;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.hooks.ClaudeHookCatalogService;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.util.ClaudeConfigDir;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 扫描 Claude hooks(全局 + 项目两级 settings)并经 {@code HOOKS_DATA} 下发目录
 * 结果。扫描是纯磁盘 IO(settings.json + 私有状态库),放共享执行器;低频用户
 * 操作,服务按需构造(与 ClaudeHistoryService 同模式,不做字段级缓存)。
 */
public class GetHooksActionHandler implements FrontendActionHandler<String> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.GET_HOOKS;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext handlerContext = context.handlerContext();
        String projectRoot = projectRoot(handlerContext);
        java.util.concurrent.CompletableFuture
                .supplyAsync(() -> new ClaudeHookCatalogService(userHome(), claudeDir()).scan(projectRoot),
                        AppExecutorUtil.getAppExecutorService())
                .whenComplete((catalog, error) -> ApplicationManager.getApplication().invokeLater(() -> {
                    JsonObject result = error != null ? errorCatalog(error) : catalog;
                    handlerContext.dispatchEvent(
                            DownstreamEvent.HOOKS_DATA.value(),
                            GsonHolder.GSON.toJson(result));
                }));
    }

    static JsonObject errorCatalog(Throwable error) {
        JsonObject catalog = new JsonObject();
        catalog.addProperty("schemaVersion", 1);
        catalog.add("items", new com.google.gson.JsonArray());
        catalog.add("sources", new com.google.gson.JsonArray());
        catalog.add("capabilities", new com.google.gson.JsonArray());
        catalog.addProperty("readOnly", true);
        catalog.addProperty("error", errorMessage(error));
        return catalog;
    }

    static String projectRoot(HandlerContext handlerContext) {
        try {
            com.intellij.openapi.project.Project project = handlerContext.getProject();
            return project != null ? project.getBasePath() : null;
        } catch (Exception e) {
            return null;
        }
    }

    static Path userHome() {
        return Paths.get(com.github.claudecodegui.bridge.NodeDetector.resolveHomeForFileOps());
    }

    static Path claudeDir() {
        return ClaudeConfigDir.current();
    }

    private static String errorMessage(Throwable error) {
        Throwable cause = error.getCause() == null ? error : error.getCause();
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
