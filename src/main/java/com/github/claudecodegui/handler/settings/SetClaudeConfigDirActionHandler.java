package com.github.claudecodegui.handler.settings;

import com.github.claudecodegui.bridge.NodeDetector;
import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.i18n.ClaudeCodeGuiBundle;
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

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * OCP typed handler:set_claude_config_dir → 校验并持久化 Claude 配置目录设置。
 *
 * <p>CEF 线程同步解析 JSON(纯解析无 I/O)→ 后台线程校验/保存(避免阻塞 CEF IO 线程)
 * → 经 {@code config.claude_config_dir} 回传保存后的设置串 + {@code toast.switch_success},
 * 失败时 {@code toast.error} 且不落盘。空串表示清除设置(回到默认 {@code ~/.claude})。
 *
 * <p>校验规则与 {@link ClaudeConfigDir} 解析一致:经 {@code ~} 展开后必须是绝对路径;
 * WSL 节点下 Linux 形式路径需能转换为 Windows UNC 形式供插件读文件。
 * 保存后文件读取方按次调用 {@link ClaudeConfigDir#current()} 即时生效,无需重启;
 * CLI 子进程在下次 spawn 时经环境注入获得新的 {@code CLAUDE_CONFIG_DIR}。
 */
public final class SetClaudeConfigDirActionHandler implements FrontendActionHandler<String> {

    private static final Logger LOG = Logger.getInstance(SetClaudeConfigDirActionHandler.class);
    private static final Gson GSON = GsonHolder.GSON;

    @Override
    public UpstreamAction action() {
        return UpstreamAction.SET_CLAUDE_CONFIG_DIR;
    }

    @Override
    public Class<String> payloadType() {
        return String.class;
    }

    @Override
    public void handle(String payload, FrontendActionContext context) {
        HandlerContext ctx = context.handlerContext();

        // Parse path on the CEF IO thread — pure JSON parsing, no I/O, safe to do synchronously
        String parsed = null;
        try {
            JsonObject json = GSON.fromJson(payload, JsonObject.class);
            if (json != null && json.has("path") && !json.get("path").isJsonNull()) {
                parsed = json.get("path").getAsString();
            }
        } catch (Exception e) {
            LOG.error("[SetClaudeConfigDirActionHandler] Failed to parse set_claude_config_dir content: " + e.getMessage(), e);
            ApplicationManager.getApplication().invokeLater(() ->
                ctx.dispatchEvent(DownstreamEvent.TOAST_ERROR.value(),
                        ClaudeCodeGuiBundle.message("claudeConfigDir.saveFailed", e.getMessage()))
            );
            return;
        }
        final String pathArg = parsed != null ? parsed.trim() : "";

        CompletableFuture.runAsync(() -> {
            try {
                String failure = validate(pathArg);
                if (failure != null) {
                    sendFailure(ctx, failure);
                    return;
                }

                PropertiesComponent props = PropertiesComponent.getInstance();
                if (pathArg.isEmpty()) {
                    props.unsetValue(ClaudeConfigDir.CONFIG_DIR_PROPERTY_KEY);
                    LOG.info("[SetClaudeConfigDirActionHandler] Cleared Claude config dir setting");
                } else {
                    props.setValue(ClaudeConfigDir.CONFIG_DIR_PROPERTY_KEY, pathArg);
                    LOG.info("[SetClaudeConfigDirActionHandler] Saved Claude config dir setting: " + pathArg);
                }

                GetClaudeConfigDirActionHandler.sendPath(ctx, pathArg);
                ApplicationManager.getApplication().invokeLater(() ->
                    ctx.dispatchEvent(DownstreamEvent.TOAST_SWITCH_SUCCESS.value(),
                        pathArg.isEmpty() ? ClaudeCodeGuiBundle.message("claudeConfigDir.resetToDefault")
                                          : ClaudeCodeGuiBundle.message("claudeConfigDir.saved"))
                );
            } catch (Exception e) {
                LOG.error("[SetClaudeConfigDirActionHandler] Failed to set Claude config dir: " + e.getMessage(), e);
                sendFailure(ctx, e.getMessage());
            }
        }, AppExecutorUtil.getAppExecutorService()).exceptionally(ex -> {
            LOG.error("[SetClaudeConfigDirActionHandler] Unexpected error in handle: " + ex.getMessage(), ex);
            return null;
        });
    }

    /** Mirrors {@link ClaudeConfigDir} resolution: the candidate must become an absolute plugin-readable path. */
    private static String validate(String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        boolean wslNode = ClaudeConfigDir.isWslNode();
        try {
            Path expanded = ClaudeConfigDir.expand(raw, NodeDetector.resolveHomeForFileOps(), wslNode,
                    WslUncConverter.INSTANCE);
            if (expanded == null || !expanded.isAbsolute()) {
                return ClaudeCodeGuiBundle.message("claudeConfigDir.notAbsolute", raw);
            }
        } catch (InvalidPathException e) {
            return ClaudeCodeGuiBundle.message("claudeConfigDir.invalidPath", raw);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        return null;
    }

    private static void sendFailure(HandlerContext ctx, String message) {
        ApplicationManager.getApplication().invokeLater(() ->
            ctx.dispatchEvent(DownstreamEvent.TOAST_ERROR.value(),
                    ClaudeCodeGuiBundle.message("claudeConfigDir.saveFailed", message))
        );
    }

    /** Linux→UNC conversion that reports unconvertible WSL paths as a validation failure. */
    private static final class WslUncConverter implements java.util.function.UnaryOperator<String> {
        static final WslUncConverter INSTANCE = new WslUncConverter();

        @Override
        public String apply(String linuxPath) {
            String unc = com.github.claudecodegui.util.WslPathUtil.convertWslPathToWindowsUnc(linuxPath);
            if (unc == null) {
                throw new IllegalArgumentException(
                        ClaudeCodeGuiBundle.message("claudeConfigDir.wslNotConvertible", linuxPath));
            }
            return unc;
        }
    }
}
