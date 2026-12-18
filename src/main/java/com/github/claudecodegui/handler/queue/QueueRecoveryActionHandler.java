package com.github.claudecodegui.handler.queue;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;

/** Typed handler for {@link UpstreamAction#QUEUE_RECOVERY}; the payload carries one sub-action. */
public class QueueRecoveryActionHandler implements FrontendActionHandler<String> {
    private final QueueRecoveryService service;
    public QueueRecoveryActionHandler(QueueRecoveryService service) { this.service = service; }
    @Override public UpstreamAction action() { return UpstreamAction.QUEUE_RECOVERY; }
    @Override public Class<String> payloadType() { return String.class; }
    @Override public void handle(String payload, FrontendActionContext context) { service.handle(payload); }
}
