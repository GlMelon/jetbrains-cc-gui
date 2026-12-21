package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.session.ClaudeSession;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.util.concurrent.CompletableFuture;

/**
 * 单轮 seek 请求(B2 跨分页提问导航):按轮号切 {@code [turn, turn+1)} 区间
 * (含该轮全部工具往返),产出与 {@code updateMessages} 同形的前端 JSON。只读
 * seek,不动活会话与既有分页游标;失败(含轮号漂移)一律应答 error。
 */
public class LoadHistoryTurnActionHandler implements FrontendActionHandler<HistoryTurnRequest> {

    @Override
    public UpstreamAction action() {
        return UpstreamAction.LOAD_HISTORY_TURN;
    }

    @Override
    public Class<HistoryTurnRequest> payloadType() {
        return HistoryTurnRequest.class;
    }

    @Override
    public void handle(HistoryTurnRequest payload, FrontendActionContext context) {
        HandlerContext handlerContext = context.handlerContext();
        String requestId = payload == null ? null : payload.requestId();
        String sessionId = payload == null ? null : LoadTurnDirectoryActionHandler.normalize(payload.sessionId());
        Integer turn = payload == null ? null : payload.turn();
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
        if (turn == null || turn < 0) {
            HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                    "turn is required and must be non-negative");
            return;
        }
        ClaudeSession session = handlerContext.getSession();
        if (!LoadCodexHistoryPageActionHandler.isCurrentSession(handlerContext, session, sessionId)) {
            HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                    "The requested session is no longer active");
            return;
        }

        String cwd = session.getCwd();
        int requestedTurn = turn;
        CompletableFuture.supplyAsync(
                        // 低频用户操作,按需构造(与分页 handler 同源的全量读取入口)。
                        () -> new HistoryTurnDirectoryService().readTurnJson(
                                handlerContext.getCurrentProvider(), sessionId, cwd, requestedTurn),
                        AppExecutorUtil.getAppExecutorService())
                .whenComplete((messagesJson, error) -> ApplicationManager.getApplication().invokeLater(() -> {
                    // 会话已切换:迟到读丢弃(前端按 requestId 超时兜底,不悬挂)。
                    if (!LoadCodexHistoryPageActionHandler.isCurrentSession(handlerContext, session, sessionId)) {
                        return;
                    }
                    if (error != null) {
                        HistoryDirectoryResultDispatcher.dispatchError(handlerContext, requestId, sessionId,
                                LoadCodexHistoryPageActionHandler.errorMessage(error));
                        return;
                    }
                    HistoryDirectoryResultDispatcher.dispatchTurn(handlerContext, requestId, sessionId, messagesJson);
                }));
    }
}
