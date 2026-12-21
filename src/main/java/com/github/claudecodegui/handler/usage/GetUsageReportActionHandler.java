package com.github.claudecodegui.handler.usage;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.usage.UsageStatisticsService;
import com.google.gson.JsonObject;

/**
 * Typed handler for {@link UpstreamAction#GET_USAGE_REPORT}: aggregates the published rows
 * for a filter (the sunk webview report.worker path) and pushes a USAGE_REPORT downstream.
 */
public class GetUsageReportActionHandler implements FrontendActionHandler<String> {
    private final UsageStatisticsService service;

    public GetUsageReportActionHandler(UsageStatisticsService service) { this.service = service; }
    @Override public UpstreamAction action() { return UpstreamAction.GET_USAGE_REPORT; }
    @Override public Class<String> payloadType() { return String.class; }
    @Override public void handle(String payload, FrontendActionContext context) {
        JsonObject args = UsageActionPayloads.parse(payload);
        if (args == null) {
            return;
        }
        service.report(UsageActionPayloads.requestId(args), UsageActionPayloads.filter(args));
    }
}
