package com.github.claudecodegui.handler.session;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;

/**
 * Handler for STEER_QUEUED_MESSAGE action (B1 mid-turn 注入).
 * Delegates to {@link SessionActionHandlers}.
 */
public class SteerQueuedMessageActionHandler implements FrontendActionHandler<com.google.gson.JsonObject> {

    private final SessionActionHandlers handlers;

    public SteerQueuedMessageActionHandler(SessionActionHandlers handlers) {
        this.handlers = handlers;
    }

    @Override
    public UpstreamAction action() {
        return UpstreamAction.STEER_QUEUED_MESSAGE;
    }

    @Override
    public Class<com.google.gson.JsonObject> payloadType() {
        return com.google.gson.JsonObject.class;
    }

    @Override
    public void handle(com.google.gson.JsonObject payload, FrontendActionContext context) {
        handlers.handleSteerQueuedMessage(payload);
    }
}
