package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.provider.gemini.GeminiHistoryReader;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Set;

/**
 * Gemini(Antigravity agy)会话历史适配器:~/.gemini/antigravity-cli 下的本地 SQLite
 * (conversations/&lt;uuid&gt;.db,只读 JDBC 解析)。支持 DELETE(删库并清理 sidecar);
 * 无 ARCHIVE。会话列表 JSON 由 reader 直接产出:{success,sessions[],total,sessionCount,provider}。
 * 对称 {@link OmpHistoryProviderAdapter}。
 */
final class GeminiHistoryProviderAdapter implements HistoryProviderAdapter {

    private final GeminiHistoryReader reader;

    GeminiHistoryProviderAdapter() {
        this(new GeminiHistoryReader());
    }

    GeminiHistoryProviderAdapter(GeminiHistoryReader reader) {
        this.reader = reader;
    }

    @Override
    public ProviderType provider() {
        return ProviderType.GEMINI;
    }

    @Override
    public Set<HistoryCapability> capabilities() {
        return Set.of(HistoryCapability.DELETE);
    }

    @Override
    public String loadSessionsJson(String projectPath) {
        return reader.getSessionsForProjectAsJson(projectPath);
    }

    @Override
    public HistoryMessageBatch loadMessages(String sessionId, String projectPath, HistoryMessageReadPolicy policy) {
        List<JsonObject> all;
        try {
            all = reader.getSessionMessages(sessionId, projectPath);
        } catch (Exception e) {
            // 读失败降级空批次(与前端「会话可能已被清理」语义一致,不炸历史面板)
            all = List.of();
        }
        BoundedHistoryMessageCollector collector = new BoundedHistoryMessageCollector(policy);
        all.forEach(collector::append);
        return collector.toBatch();
    }

    @Override
    public HistoryDeleteResult deleteSession(String sessionId, String projectPath) {
        boolean deleted;
        try {
            deleted = reader.deleteSession(sessionId, projectPath);
        } catch (Exception e) {
            deleted = false;
        }
        return new HistoryDeleteResult(deleted, deleted ? 1 : 0);
    }

    @Override
    public void clearCache(String projectPath) {
        // gemini 历史 reader 自带 SQLite 连接级缓存,无面板级缓存面
    }
}
