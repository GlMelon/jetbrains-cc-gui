package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.cache.SessionIndexCache;
import com.github.claudecodegui.cache.SessionIndexManager;
import com.github.claudecodegui.provider.codex.CodexHistoryReader;
import com.github.claudecodegui.provider.common.GitRepositorySessionMatcher;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.PlatformUtils;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class CodexHistoryProviderAdapter implements HistoryProviderAdapter {
    private static final Logger LOG = Logger.getInstance(CodexHistoryProviderAdapter.class);

    CodexHistoryProviderAdapter() {
    }

    @Override
    public ProviderType provider() {
        return ProviderType.CODEX;
    }

    @Override
    public Set<HistoryCapability> capabilities() {
        return Set.of(HistoryCapability.DELETE);
    }

    @Override
    public String loadSessionsJson(String projectPath) {
        GitRepositorySessionMatcher matcher = ClaudeHistoryProviderAdapter.repositoryMatcher(projectPath);
        java.util.function.Predicate<String> additionalMatch = matcher != null && matcher.hasRepository() ? matcher : null;
        return new CodexHistoryReader().getSessionsForProjectAsJson(projectPath, additionalMatch);
    }

    @Override
    public HistoryMessageBatch loadMessages(
            String sessionId,
            String projectPath,
            HistoryMessageReadPolicy policy
    ) {
        BoundedHistoryMessageCollector collector = new BoundedHistoryMessageCollector(policy);
        HistoryMessageInjector.CodexMessageStreamConverter converter =
                new HistoryMessageInjector.CodexMessageStreamConverter();
        new CodexHistoryReader().visitSessionMessages(
                sessionId,
                message -> converter.accept(message, collector)
        );
        return collector.toBatch();
    }

    @Override
    public HistoryDeleteResult deleteSession(String sessionId, String projectPath) throws IOException {
        String homeDir = PlatformUtils.getHomeDirectory();
        Path sessionDir = Paths.get(homeDir, ".codex", "sessions");

        if (!Files.exists(sessionDir)) {
            LOG.error("[HistoryHandler] Codex session directory not found: " + sessionDir);
            return HistoryDeleteResult.none();
        }

        List<Path> sessionFiles = HistoryDeleteService.findCodexSessionFiles(sessionDir, sessionId);
        Set<Path> failedPaths = new HashSet<>();
        for (Path sessionFile : sessionFiles) {
            try {
                Files.delete(sessionFile);
                LOG.info("[HistoryHandler] Deleted Codex session file: " + sessionFile);
            } catch (Exception e) {
                failedPaths.add(sessionFile);
                LOG.error("[HistoryHandler] Failed to delete Codex session file: "
                        + sessionFile + " - " + e.getMessage(), e);
            }
        }
        boolean deleted = HistoryDeleteService.isCodexSessionDeletionComplete(sessionFiles, failedPaths);
        return new HistoryDeleteResult(deleted, 0);
    }

    @Override
    public void clearCache(String projectPath) {
        SessionIndexCache.getInstance().clearAllCodexCache();
        SessionIndexManager.getInstance().clearAllCodexIndex();
    }

    static boolean isCodexSessionFileMatch(Path path, String sessionId) {
        if (path == null || sessionId == null || sessionId.isEmpty()) {
            return false;
        }
        String fileName = path.getFileName().toString();
        return fileName.endsWith("-" + sessionId + ".jsonl");
    }
}
