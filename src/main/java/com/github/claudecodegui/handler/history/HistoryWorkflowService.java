package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.handler.NodeJsServiceCaller;
import com.github.claudecodegui.handler.core.HandlerContext;
import com.github.claudecodegui.handler.queue.QueueRecoveryService;
import com.github.claudecodegui.protocol.DownstreamEvent;
import com.github.claudecodegui.session.SessionCapabilityMetadataStore;
import com.github.claudecodegui.util.AttachmentStorageService;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Unified workflow for history list refresh, deletion, metadata cleanup, and cache invalidation.
 * Provider-specific storage details remain inside {@link HistoryProviderAdapter} implementations.
 */
class HistoryWorkflowService {
    private static final Logger LOG = Logger.getInstance(HistoryWorkflowService.class);

    private final HistoryProviderRegistry providerRegistry;
    private final HistoryProjectPathResolver projectPathResolver;
    private final HistorySessionsJsonEnhancer sessionsJsonEnhancer;
    private final HistoryLoadService historyLoadService;
    private final NodeJsServiceCaller nodeJsServiceCaller;
    private final HandlerContext context;
    private final Supplier<String> projectPathSupplier;
    private final BiConsumer<String, String> attachmentCleanup;
    private final Consumer<String> metadataCleanup;
    private final SessionCapabilityMetadataStore capabilityMetadataStore;

    HistoryWorkflowService(HandlerContext context,
                           HistoryProviderRegistry providerRegistry,
                           HistoryProjectPathResolver projectPathResolver,
                           HistorySessionsJsonEnhancer sessionsJsonEnhancer,
                           HistoryLoadService historyLoadService,
                           NodeJsServiceCaller nodeJsServiceCaller) {
        this(context, providerRegistry, projectPathResolver, sessionsJsonEnhancer, historyLoadService,
                nodeJsServiceCaller, () -> projectPathResolver.resolve(context), null, null,
                SessionCapabilityMetadataStore.getInstance());
    }

    HistoryWorkflowService(HandlerContext context,
                           HistoryProviderRegistry providerRegistry,
                           HistoryProjectPathResolver projectPathResolver,
                           HistorySessionsJsonEnhancer sessionsJsonEnhancer,
                           HistoryLoadService historyLoadService,
                           NodeJsServiceCaller nodeJsServiceCaller,
                           Supplier<String> projectPathSupplier,
                           BiConsumer<String, String> attachmentCleanup,
                           Consumer<String> metadataCleanup) {
        this(context, providerRegistry, projectPathResolver, sessionsJsonEnhancer, historyLoadService,
                nodeJsServiceCaller, projectPathSupplier, attachmentCleanup, metadataCleanup,
                SessionCapabilityMetadataStore.getInstance());
    }

    HistoryWorkflowService(HandlerContext context,
                           HistoryProviderRegistry providerRegistry,
                           HistoryProjectPathResolver projectPathResolver,
                           HistorySessionsJsonEnhancer sessionsJsonEnhancer,
                           HistoryLoadService historyLoadService,
                           NodeJsServiceCaller nodeJsServiceCaller,
                           Supplier<String> projectPathSupplier,
                           BiConsumer<String, String> attachmentCleanup,
                           Consumer<String> metadataCleanup,
                           SessionCapabilityMetadataStore capabilityMetadataStore) {
        this.context = context;
        this.providerRegistry = providerRegistry;
        this.projectPathResolver = projectPathResolver;
        this.sessionsJsonEnhancer = sessionsJsonEnhancer;
        this.historyLoadService = historyLoadService;
        this.nodeJsServiceCaller = nodeJsServiceCaller;
        this.projectPathSupplier = projectPathSupplier;
        this.attachmentCleanup = attachmentCleanup;
        this.metadataCleanup = metadataCleanup;
        this.capabilityMetadataStore = capabilityMetadataStore;
    }

    void refresh(String provider) {
        LOG.info("[HistoryHandler] ========== 开始加载历史数据 ========== provider=" + provider);
        try {
            String projectPath = resolveProjectPath();
            if (projectPath == null) {
                LOG.warn("[HistoryHandler] Project base path is null");
                historyLoadService.dispatchHistoryDataError("Project base path is null");
                return;
            }

            HistoryProviderAdapter adapter = providerRegistry.adapter(provider);
            LOG.info("[HistoryHandler] 使用 history provider 读取会话: " + adapter.provider().value());
            String historyJson = adapter.loadSessionsJson(projectPath);
            HistoryCapabilities capabilities = HistoryCapabilities.from(adapter);
            String finalJson = sessionsJsonEnhancer.enhance(adapter.provider().value(), historyJson, capabilities);
            LOG.info("[HistoryHandler] 历史数据增强完成，JSON 长度: " + finalJson.length());
            historyLoadService.dispatchHistoryData(finalJson);
        } catch (Exception e) {
            LOG.error("[HistoryHandler] 加载历史数据失败: " + e.getMessage(), e);
            historyLoadService.dispatchHistoryDataError(e.getMessage());
        }
    }

    HistoryDeleteResult deleteOne(String provider, String sessionId) {
        if (!HistoryDeleteService.isValidSessionId(sessionId)) {
            LOG.warn("[HistoryHandler] Delete session rejected: invalid sessionId");
            return HistoryDeleteResult.none();
        }
        HistoryDeleteResult result = deleteWithoutRefresh(provider, sessionId);
        if (result.mainDeleted()) {
            QueueRecoveryService.clearDeleted(resolveProjectPathQuietly(), provider, List.of(sessionId));
        }
        clearCache(provider);
        refresh(provider);
        return result;
    }

    HistoryBatchDeleteResult deleteMany(String provider, List<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            LOG.warn("[HistoryHandler] Batch delete failed: empty sessionIds");
            return new HistoryBatchDeleteResult(0, 0, 0);
        }

        int mainDeletedCount = 0;
        int agentFilesDeletedCount = 0;
        for (String sessionId : sessionIds) {
            try {
                HistoryDeleteResult result = deleteWithoutRefresh(provider, sessionId);
                if (result.mainDeleted()) {
                    mainDeletedCount++;
                }
                agentFilesDeletedCount += result.agentFilesDeleted();
            } catch (Exception e) {
                LOG.error("[HistoryHandler] Batch delete single session failed: " + sessionId + " - " + e.getMessage(), e);
            }
        }

        clearCache(provider);
        if (mainDeletedCount > 0) {
            QueueRecoveryService.clearDeleted(resolveProjectPathQuietly(), provider, sessionIds);
        }
        LOG.info("[HistoryHandler] Batch delete completed - Main files: " + mainDeletedCount + "/" + sessionIds.size()
                + ", Agent files: " + agentFilesDeletedCount);
        refresh(provider);
        return new HistoryBatchDeleteResult(sessionIds.size(), mainDeletedCount, agentFilesDeletedCount);
    }

    HistoryDeleteResult deleteWithoutRefresh(String provider, String sessionId) {
        if (!HistoryDeleteService.isValidSessionId(sessionId)) {
            LOG.warn("[HistoryHandler] Delete session rejected: invalid sessionId");
            return HistoryDeleteResult.none();
        }

        try {
            String projectPath = resolveProjectPath();
            HistoryProviderAdapter adapter = providerRegistry.adapter(provider);
            if (!adapter.supports(HistoryCapability.DELETE)) {
                LOG.warn("[HistoryHandler] Delete session rejected: provider does not support deletion: "
                        + adapter.provider().value());
                return HistoryDeleteResult.none();
            }
            HistoryDeleteResult result = adapter.deleteSession(sessionId, projectPath);
            cleanupSessionMetadata(adapter.provider().value(), sessionId);
            cleanupSessionAttachments(adapter.provider().value(), sessionId);
            LOG.info("[HistoryHandler] Delete completed - Main file: "
                    + (result.mainDeleted() ? "deleted" : "not found")
                    + ", Agent files: " + result.agentFilesDeleted());
            return result;
        } catch (IOException e) {
            LOG.error("[HistoryHandler] Delete session failed: " + e.getMessage(), e);
            return HistoryDeleteResult.none();
        } catch (Exception e) {
            LOG.error("[HistoryHandler] Delete session failed: " + e.getMessage(), e);
            return HistoryDeleteResult.none();
        }
    }


    HistoryBatchArchiveResult archiveMany(String provider, List<String> sessionIds) {
        List<String> requestedSessionIds = sessionIds == null
                ? List.of()
                : sessionIds.stream().distinct().toList();
        if (requestedSessionIds.isEmpty()) {
            LOG.warn("[HistoryHandler] Batch archive failed: empty sessionIds");
            return HistoryBatchArchiveResult.none(requestedSessionIds);
        }

        try {
            String projectPath = resolveProjectPath();
            HistoryProviderAdapter adapter = providerRegistry.adapter(provider);
            if (!adapter.supports(HistoryCapability.ARCHIVE)) {
                LOG.warn("[HistoryHandler] Archive sessions rejected: provider does not support archive: "
                        + adapter.provider().value());
                return HistoryBatchArchiveResult.none(requestedSessionIds);
            }

            List<String> archivedSessionIds = new java.util.ArrayList<>();
            for (String sessionId : requestedSessionIds) {
                if (!HistoryDeleteService.isValidSessionId(sessionId)) {
                    LOG.warn("[HistoryHandler] Archive session rejected: invalid sessionId");
                    continue;
                }
                try {
                    HistoryArchiveResult result = adapter.archiveSession(sessionId, projectPath);
                    if (result.archived()) {
                        archivedSessionIds.add(sessionId);
                    }
                } catch (Exception e) {
                    LOG.error("[HistoryHandler] Archive single session failed: " + sessionId
                            + " - " + e.getMessage(), e);
                }
            }

            clearCache(provider);
            refresh(provider);
            return new HistoryBatchArchiveResult(requestedSessionIds, archivedSessionIds);
        } catch (Exception e) {
            LOG.error("[HistoryHandler] Archive sessions failed: " + e.getMessage(), e);
            return HistoryBatchArchiveResult.none(requestedSessionIds);
        }
    }

    void clearCache(String provider) {
        try {
            String projectPath = resolveProjectPath();
            providerRegistry.adapter(provider).clearCache(projectPath);
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to clean up cache (does not affect deletion): " + e.getMessage());
        }
    }

    private String resolveProjectPath() {
        if (projectPathSupplier != null) {
            return projectPathSupplier.get();
        }
        return projectPathResolver.resolve(context);
    }

    /** Best-effort project path for cleanup hooks; null lets the callee skip. */
    private String resolveProjectPathQuietly() {
        try {
            return resolveProjectPath();
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to resolve project path for cleanup: " + e.getMessage());
            return null;
        }
    }

    // ── Paged history list (shared slice path for every provider) ──

    /**
     * Loads one page of the history session list. The provider adapter still
     * serves its full (cached) session-metadata JSON; only the requested slice
     * is dispatched to the webview so a large history never travels or parses
     * as one blob. {@code fallbackProvider} substitutes a payload without one.
     */
    void loadPage(String payloadJson, String fallbackProvider) {
        HistoryListPageRequest request = HistoryListPageRequest.parse(payloadJson);
        String provider = request.provider() != null ? request.provider() : fallbackProvider;
        try {
            String projectPath = resolveProjectPath();
            if (projectPath == null) {
                LOG.warn("[HistoryHandler] Project base path is null");
                dispatchPageError(provider, "Project base path is null");
                return;
            }
            HistoryProviderAdapter adapter = providerRegistry.adapter(provider);
            LOG.debug("[HistoryHandler] history page request: provider=" + adapter.provider().value()
                    + " offset=" + request.offset() + " pageSize=" + request.pageSize());
            String historyJson = adapter.loadSessionsJson(projectPath);
            HistoryCapabilities capabilities = HistoryCapabilities.from(adapter);
            String enhancedJson = sessionsJsonEnhancer.enhance(adapter.provider().value(), historyJson, capabilities);
            String pageJson = buildPagePayload(adapter.provider().value(), enhancedJson, request);
            context.dispatchEvent(DownstreamEvent.HISTORY_PAGE_INFO.value(), pageJson);
        } catch (Exception e) {
            LOG.error("[HistoryHandler] Failed to load history page: " + e.getMessage(), e);
            dispatchPageError(provider, e.getMessage());
        }
    }

    private void dispatchPageError(String provider, String message) {
        JsonObject payload = new JsonObject();
        payload.addProperty("provider", provider);
        payload.addProperty("error", message != null ? message : "unknown error");
        context.dispatchEvent(DownstreamEvent.HISTORY_PAGE_ERROR.value(), payload.toString());
    }

    /**
     * Slices the enhanced sessions JSON into one page payload. Static and pure
     * so the offset/hasMore contract stays unit-testable without a live
     * registry. Page-independent metadata (favorites, capabilities) only rides
     * on the first page; later pages merge into state that already holds it.
     * The session count travels as {@code sessionCount} — the legacy
     * {@code total} field means total messages and is passed through untouched
     * so the existing info bar keeps its meaning.
     */
    static String buildPagePayload(String provider, String enhancedJson, HistoryListPageRequest request) {
        JsonObject payload = new JsonObject();
        payload.addProperty("provider", provider);
        payload.addProperty("offset", request.offset());
        JsonArray pageSessions = new JsonArray();
        int sessionCount = 0;
        JsonObject root = JsonParser.parseString(enhancedJson).getAsJsonObject();
        if (root.has("sessions") && root.get("sessions").isJsonArray()) {
            JsonArray all = root.getAsJsonArray("sessions");
            sessionCount = all.size();
            int from = Math.min(request.offset(), sessionCount);
            int to = Math.min(from + request.pageSize(), sessionCount);
            for (int i = from; i < to; i++) {
                pageSessions.add(all.get(i));
            }
        }
        payload.add("sessions", pageSessions);
        payload.addProperty("sessionCount", sessionCount);
        if (root.has("total") && root.get("total").isJsonPrimitive()) {
            payload.add("total", root.get("total"));
        }
        payload.addProperty("hasMore", request.offset() + pageSessions.size() < sessionCount);
        if (request.offset() > 0) {
            payload.addProperty("success", true);
            return payload.toString();
        }
        if (root.has("success") && root.get("success").isJsonPrimitive()) {
            payload.addProperty("success", root.get("success").getAsBoolean());
        } else {
            payload.addProperty("success", true);
        }
        if (root.has("favorites")) {
            payload.add("favorites", root.get("favorites"));
        }
        if (root.has("capabilities")) {
            payload.add("capabilities", root.get("capabilities"));
        }
        return payload.toString();
    }

    private void cleanupSessionMetadata(String provider, String sessionId) {
        if (capabilityMetadataStore != null) {
            capabilityMetadataStore.remove(provider, sessionId);
        }
        if (metadataCleanup != null) {
            metadataCleanup.accept(sessionId);
            return;
        }
        try {
            nodeJsServiceCaller.callNodeJsFavoritesService("removeFavorite", sessionId);
            nodeJsServiceCaller.callNodeJsDeleteTitle(sessionId);
            LOG.info("[HistoryHandler] Cleaned up session metadata");
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to clean up metadata (does not affect deletion): " + e.getMessage());
        }
    }

    private void cleanupSessionAttachments(String provider, String sessionId) {
        if (attachmentCleanup != null) {
            attachmentCleanup.accept(provider, sessionId);
            return;
        }
        try {
            AttachmentStorageService storageService = AttachmentStorageService.getInstance();
            storageService.deleteSessionRecords(provider, sessionId);
            storageService.cleanupOrphanedResources(storageService.collectAllReferencedHashes());
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to clean up session attachments: " + e.getMessage());
        }
    }
}


