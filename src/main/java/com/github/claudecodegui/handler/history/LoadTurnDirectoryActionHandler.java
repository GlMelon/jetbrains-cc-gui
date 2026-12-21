package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.session.ClaudeSession;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 提问目录索引请求(B2 跨分页提问导航):读取整场会话的 human user 提问清单,
 * 前端按当前分页游标(fromTurn)过滤出尚未加载的更早部分做跨页搜索。
 *
 * <p>只读 seek,不动活会话与分页游标;provider 路由/白名单/会话身份校验与
 * {@link LoadCodexHistoryPageActionHandler} 同源。失败(含会话已切换前的同步失败)
 * 一律应答 error,不允许静默丢弃。
 */
public class LoadTurnDirectoryActionHandler implements FrontendActionHandler<TurnDirectoryRequest> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.LOAD_TURN_DIRECTORY;
    }

    @Override
    public Class<TurnDirectoryRequest> payloadType() {
        return TurnDirectoryRequest.class;
    }

    @Override
    public void handle(TurnDirectoryRequest payload, FrontendActionContext context) {
        HandlerContext handlerContext = context.handlerContext();
        String requestId = payload == null ? null : payload.requestId();
        String sessionId = payload == null ? null : normalize(payload.sessionId());
        if (!HistoryDirectoryResultDispatcher.isValidRequestId(requestId)) {
            HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                    "requestId is invalid");
            return;
        }
        if (sessionId == null) {
            HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, null,
                    "sessionId is required");
            return;
        }
        ClaudeSession session = handlerContext.getSession();
        if (!LoadCodexHistoryPageActionHandler.isCurrentSession(handlerContext, session, sessionId)) {
            HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                    "The requested session is no longer active");
            return;
        }

        String cwd = session.getCwd();
        CompletableFuture.supplyAsync(
                        // 低频用户操作,按需构造(与分页 handler 同源的全量读取入口)。
                        () -> new HistoryTurnDirectoryService().readIndex(
                                handlerContext.getCurrentProvider(), sessionId, cwd),
                        AppExecutorUtil.getAppExecutorService())
                .whenComplete((prompts, error) -> ApplicationManager.getApplication().invokeLater(() -> {
                    // 会话已切换:迟到读丢弃(前端按 requestId 超时兜底,不悬挂)。
                    if (!LoadCodexHistoryPageActionHandler.isCurrentSession(handlerContext, session, sessionId)) {
                        return;
                    }
                    if (error != null) {
                        HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                                LoadCodexHistoryPageActionHandler.errorMessage(error));
                        return;
                    }
                    HistoryDirectoryResultDispatcher.dispatchIndex(handlerContext, requestId, sessionId, prompts);
                }));
    }

    static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
