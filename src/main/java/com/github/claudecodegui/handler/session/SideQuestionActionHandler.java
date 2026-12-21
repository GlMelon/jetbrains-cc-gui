package com.github.claudecodegui.handler.session;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;

/**
 * Handler for ASK_SIDE_QUESTION / CANCEL_SIDE_QUESTION(/btw 侧问)。
 * Delegates to {@link SessionActionHandlers}.
 */
public class SideQuestionActionHandler implements FrontendActionHandler<com.google.gson.JsonObject> {

    private final SessionActionHandlers handlers;
    private final UpstreamAction action;

    public SideQuestionActionHandler(SessionActionHandlers handlers, UpstreamAction action) {
        this.handlers = handlers;
        this.action = action;
    }

    @Override
    public UpstreamAction action() {
        return action;
    }

    @Override
    public Class<com.google.gson.JsonObject> payloadType() {
        return com.google.gson.JsonObject.class;
    }

    @Override
    public void handle(com.google.gson.JsonObject payload, FrontendActionContext context) {
        if (action == UpstreamAction.CANCEL_SIDE_QUESTION) {
            handlers.handleCancelSideQuestion(payload);
        } else {
            handlers.handleAskSideQuestion(payload);
        }
    }
}
