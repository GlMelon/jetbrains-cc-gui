package com.github.claudecodegui.handler.history;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Paged history-list request payload: {@code {provider, offset, pageSize}}.
 * <p>
 * Values are defensively clamped so a malformed payload can never produce an
 * unbounded or negative page; a missing provider lets the caller substitute
 * the active provider.
 */
record HistoryListPageRequest(String provider, int offset, int pageSize) {

    static final String DEFAULT_PROVIDER = null;
    static final int DEFAULT_PAGE_SIZE = 100;
    static final int MAX_PAGE_SIZE = 500;

    static HistoryListPageRequest parse(String payloadJson) {
        String provider = DEFAULT_PROVIDER;
        int offset = 0;
        int pageSize = DEFAULT_PAGE_SIZE;
        if (payloadJson != null && !payloadJson.isEmpty()) {
            try {
                JsonObject obj = JsonParser.parseString(payloadJson).getAsJsonObject();
                if (obj.has("provider") && !obj.get("provider").isJsonNull()) {
                    String parsed = obj.get("provider").getAsString();
                    if (!parsed.isEmpty()) {
                        provider = parsed;
                    }
                }
                if (obj.has("offset") && !obj.get("offset").isJsonNull()) {
                    offset = Math.max(0, obj.get("offset").getAsInt());
                }
                if (obj.has("pageSize") && !obj.get("pageSize").isJsonNull()) {
                    pageSize = Math.min(MAX_PAGE_SIZE, Math.max(1, obj.get("pageSize").getAsInt()));
                }
            } catch (Exception ignored) {
                // Malformed payload falls back to the first default page.
            }
        }
        return new HistoryListPageRequest(provider, offset, pageSize);
    }
}
