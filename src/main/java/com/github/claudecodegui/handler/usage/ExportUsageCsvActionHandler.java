package com.github.claudecodegui.handler.usage;

import com.github.claudecodegui.handler.core.FrontendActionContext;
import com.github.claudecodegui.handler.core.FrontendActionHandler;
import com.github.claudecodegui.protocol.UpstreamAction;
import com.github.claudecodegui.usage.UsageStatisticsService;
import com.google.gson.JsonObject;

/** Typed handler for {@link UpstreamAction#EXPORT_USAGE_CSV}: aggregates and saves the daily CSV. */
public class ExportUsageCsvActionHandler implements FrontendActionHandler<String> {
    private final UsageStatisticsService service;

    public ExportUsageCsvActionHandler(UsageStatisticsService service) { this.service = service; }
    @Override public UpstreamAction action() { return UpstreamAction.EXPORT_USAGE_CSV; }
    @Override public Class<String> payloadType() { return String.class; }
    @Override public void handle(String payload, FrontendActionContext context) {
        JsonObject args = UsageActionPayloads.parse(payload);
        if (args == null) {
            return;
        }
        service.exportCsv(UsageActionPayloads.requestId(args), UsageActionPayloads.filter(args));
    }
}
