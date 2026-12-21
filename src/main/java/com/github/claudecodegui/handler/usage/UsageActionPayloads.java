package com.github.claudecodegui.handler.usage;

import com.github.claudecodegui.usage.UsageReportAggregator;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

/** Shared payload extraction for the usage typed handlers; invalid payloads yield null and are dropped. */
final class UsageActionPayloads {
    private static final Gson GSON = new Gson();

    private UsageActionPayloads() {}

    static JsonObject parse(String payload) {
        try {
            return GSON.fromJson(payload, JsonObject.class);
        } catch (JsonParseException malformed) {
            return null;
        }
    }

    static String requestId(JsonObject args) {
        return args.has("requestId") && args.get("requestId").isJsonPrimitive()
                ? args.get("requestId").getAsString() : null;
    }

    static String source(JsonObject args) {
        return args.has("source") && args.get("source").isJsonPrimitive()
                ? args.get("source").getAsString() : null;
    }

    static UsageReportAggregator.Filter filter(JsonObject args) {
        if (!args.has("filter") || !args.get("filter").isJsonObject()) {
            return null;
        }
        JsonObject f = args.getAsJsonObject("filter");
        try {
            return new UsageReportAggregator.Filter(f.get("period").getAsInt(),
                    f.get("from").getAsString(), f.get("to").getAsString(),
                    f.has("source") && f.get("source").isJsonPrimitive() ? f.get("source").getAsString() : "",
                    f.get("today").getAsString());
        } catch (RuntimeException malformed) {
            return null;
        }
    }
}
