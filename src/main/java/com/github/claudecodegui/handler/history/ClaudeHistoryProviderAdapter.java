package com.github.claudecodegui.handler.history;

import com.github.claudecodegui.cache.SessionIndexCache;
import com.github.claudecodegui.cache.SessionIndexManager;
import com.github.claudecodegui.common.CommonConstants;
import com.github.claudecodegui.provider.claude.ClaudeHistoryReader;
import com.github.claudecodegui.provider.common.GitRepositorySessionMatcher;
import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.ClaudeConfigDir;
import com.github.claudecodegui.util.GsonHolder;
import com.github.claudecodegui.util.PathUtils;
import com.intellij.openapi.diagnostic.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class ClaudeHistoryProviderAdapter implements HistoryProviderAdapter {
    private static final Logger LOG = Logger.getInstance(ClaudeHistoryProviderAdapter.class);

    ClaudeHistoryProviderAdapter() {
    }

    @Override
    public ProviderType provider() {
        return ProviderType.CLAUDE;
    }

    @Override
    public Set<HistoryCapability> capabilities() {
        return Set.of(HistoryCapability.DELETE);
    }

    @Override
    public String loadSessionsJson(String projectPath) {
        GitRepositorySessionMatcher matcher = repositoryMatcher(projectPath);
        java.util.function.Predicate<String> additionalMatch = matcher != null && matcher.hasRepository() ? matcher : null;
        return new ClaudeHistoryReader().getProjectDataAsJson(projectPath, additionalMatch);
    }

    /** Repository matcher when the opt-in setting is on and the project has a Git remote; else null. */
    static GitRepositorySessionMatcher repositoryMatcher(String projectPath) {
        if (!GitRepositorySessionMatcher.isEnabled(
                com.github.claudecodegui.settings.CodemossSettingsService.getInstance())) {
            return null;
        }
        GitRepositorySessionMatcher matcher = new GitRepositorySessionMatcher(projectPath);
        return matcher.hasRepository() ? matcher : null;
    }

    @Override
    public HistoryMessageBatch loadMessages(
            String sessionId,
            String projectPath,
            HistoryMessageReadPolicy policy
    ) {
        Path sessionFile = resolveSessionFile(projectPath, sessionId);
        return sessionFile == null ? HistoryMessageBatch.empty() : loadMessagesFromFile(sessionFile, policy);
    }

    static HistoryMessageBatch loadMessagesFromFile(Path sessionFile, HistoryMessageReadPolicy policy) {
        BoundedHistoryMessageCollector collector = new BoundedHistoryMessageCollector(policy);
        try (BufferedReader reader = Files.newBufferedReader(sessionFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    ClaudeHistoryReader.ConversationMessage message = GsonHolder.GSON.fromJson(
                            line,
                            ClaudeHistoryReader.ConversationMessage.class
                    );
                    if (message != null) {
                        collector.append(GsonHolder.GSON.toJsonTree(message).getAsJsonObject());
                    }
                } catch (Exception e) {
                    LOG.debug("[HistoryHandler] Failed to parse Claude history message: " + e.getMessage());
                }
            }
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to read Claude history messages: " + e.getMessage(), e);
            return HistoryMessageBatch.empty();
        }
        return collector.toBatch();
    }

    private static Path resolveSessionFile(String projectPath, String sessionId) {
        if (projectPath == null || projectPath.isBlank() || sessionId == null || sessionId.isBlank()) {
            return null;
        }
        Path projectsDir = ClaudeConfigDir.projectsDir();
        // Follow symlinked project paths like the CLI: try the canonical key
        // first, then the legacy raw key (issue #1789).
        for (String candidate : PathUtils.getSanitizedPathCandidates(projectPath)) {
            Path projectDir = projectsDir.resolve(candidate).normalize();
            Path sessionFile = projectDir.resolve(sessionId + ".jsonl").normalize();
            if (sessionFile.startsWith(projectDir) && Files.isRegularFile(sessionFile)) {
                return sessionFile;
            }
        }
        return null;
    }

    @Override
    public HistoryDeleteResult deleteSession(String sessionId, String projectPath) throws IOException {
        if (projectPath == null) {
            LOG.warn("[HistoryHandler] Project base path is null, cannot delete Claude session");
            return HistoryDeleteResult.none();
        }

        Path projectsDir = ClaudeConfigDir.projectsDir();
        List<Path> sessionDirs = PathUtils.getSanitizedPathCandidates(projectPath).stream()
                .map(projectsDir::resolve)
                .filter(Files::isDirectory)
                .collect(Collectors.toList());
        if (sessionDirs.isEmpty()) {
            LOG.error("[HistoryHandler] Claude project directory not found for: " + projectPath);
            return HistoryDeleteResult.none();
        }

        boolean mainDeleted = false;
        int agentFilesDeleted = 0;

        for (Path sessionDir : sessionDirs) {
            Path mainSessionFile = sessionDir.resolve(sessionId + ".jsonl").normalize();
            if (!mainSessionFile.startsWith(sessionDir.normalize())) {
                LOG.warn("[HistoryHandler] Refused out-of-bounds path: " + mainSessionFile);
                continue;
            }
            if (Files.exists(mainSessionFile)) {
                Files.delete(mainSessionFile);
                LOG.info("[HistoryHandler] Deleted main session file: " + mainSessionFile.getFileName());
                mainDeleted = true;
            }

            try (Stream<Path> stream = Files.list(sessionDir)) {
                List<Path> agentFiles = stream
                        .filter(path -> {
                            String filename = path.getFileName().toString();
                            return filename.startsWith("agent-") && filename.endsWith(".jsonl")
                                    && isAgentFileRelatedToSession(path, sessionId);
                        })
                        .collect(Collectors.toList());

                for (Path agentFile : agentFiles) {
                    try {
                        Files.delete(agentFile);
                        LOG.info("[HistoryHandler] Deleted related agent file: " + agentFile.getFileName());
                        agentFilesDeleted++;
                    } catch (Exception e) {
                        LOG.error("[HistoryHandler] Failed to delete agent file: "
                                + agentFile.getFileName() + " - " + e.getMessage(), e);
                    }
                }
            }
        }

        return new HistoryDeleteResult(mainDeleted, agentFilesDeleted);
    }

    @Override
    public void clearCache(String projectPath) {
        if (projectPath == null) {
            return;
        }
        SessionIndexCache.getInstance().clearProject(projectPath);
        SessionIndexManager.getInstance().clearProjectIndex(CommonConstants.PROVIDER_CLAUDE, projectPath);
    }

    private boolean isAgentFileRelatedToSession(Path agentFilePath, String sessionId) {
        try (BufferedReader reader = Files.newBufferedReader(agentFilePath, StandardCharsets.UTF_8)) {
            String line;
            int lineCount = 0;
            while ((line = reader.readLine()) != null && lineCount < 20) {
                if (line.contains("\"sessionId\":\"" + sessionId + "\"") ||
                            line.contains("\"parentSessionId\":\"" + sessionId + "\"")) {
                    LOG.debug("[HistoryHandler] Agent file " + agentFilePath.getFileName()
                            + " belongs to session " + sessionId);
                    return true;
                }
                lineCount++;
            }
            LOG.debug("[HistoryHandler] Agent file " + agentFilePath.getFileName()
                    + " does not belong to session " + sessionId);
            return false;
        } catch (Exception e) {
            LOG.warn("[HistoryHandler] Failed to read agent file "
                    + agentFilePath.getFileName() + ": " + e.getMessage());
            return false;
        }
    }
}
