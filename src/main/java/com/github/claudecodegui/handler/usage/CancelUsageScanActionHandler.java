package com.github.claudecodegui.handler.usage;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.usage.UsageStatisticsService;
import com.google.gson.JsonObject;

/** Typed handler for {@link UpstreamAction#CANCEL_USAGE_SCAN}: cancels the requesting scan (pause semantics). */
public class CancelUsageScanActionHandler implements FrontendActionHandler<String> {
    private final UsageStatisticsService service;

    public CancelUsageScanActionHandler(UsageStatisticsService service) { this.service = service; }
    @Override public UpstreamAction action() { return UpstreamAction.CANCEL_USAGE_SCAN; }
    @Override public Class<String> payloadType() { return String.class; }
    @Override public void handle(String payload, FrontendActionContext context) {
        JsonObject args = UsageActionPayloads.parse(payload);
        if (args == null) {
            return;
        }
        service.cancelScan(UsageActionPayloads.requestId(args));
    }
}
