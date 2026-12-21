package com.github.claudecodegui.skill;

import com.github.claudecodegui.session.runtime.ProviderType;
import com.github.claudecodegui.util.PlatformUtils;
import com.github.claudecodegui.util.GsonHolder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.openapi.diagnostic.Logger;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Merges built-in slash commands with skill-derived commands per provider.
 * Produces a deduplicated command list in the same JSON format as the CLI.
 */
public final class SlashCommandRegistry {

    private static final Logger LOG = Logger.getInstance(SlashCommandRegistry.class);

    private SlashCommandRegistry() {
    }

    /**
     * A slash command with name (including / prefix), description, and source.
     *
     * <p>{@code localAction} (nullable) marks commands the plugin handles locally
     * instead of forwarding to the CLI; values come from {@link LocalSlashAction}.
     */
    public record SlashCommand(
            String name,
            String description,
            String source,
            SlashCommandKind kind,
            String scope,
            String localAction
    ) {
        public SlashCommand(String name, String description, String source) {
            this(name, description, source, SlashCommandKind.COMMAND, source);
        }

        public SlashCommand(String name, String description, String source, SlashCommandKind kind, String scope) {
            this(name, description, source, kind, scope, null);
        }

        public SlashCommand withLocalAction(String action) {
            return new SlashCommand(name, description, source, kind, scope, action);
        }
    }

    /**
     * Represents a directory to scan for skills or commands, with its scope.
     */
    public record SkillScanDir(String path, String scope) {
    }

    /**
     * Represents plugin-contributed skill or command directory info.
     */
    public record PluginPath(String pluginName, String path, String type) {
    }

    // Claude built-in commands forwarded to the CLI (GUI-relevant only; CLI-only ones are excluded).
    // Plugin-local commands (/clear /resume /model /help ...) live in LOCAL_COMMANDS instead and are
    // annotated with a localAction via LOCAL_ACTION_RULES; 'local-jsx' commands (TUI UI) that have GUI
    // equivalents are included
    // Bundled skills from CLI that are userInvocable and work in GUI environment
    public static final List<SlashCommand> CLAUDE_BUILTIN = List.of(
            new SlashCommand("/compact", "Summarize conversation to free context", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/context", "Visualize current context usage as a colored grid", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/goal", "Keep working across turns until the goal condition is met", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/init", "Initialize a new CLAUDE.md file with codebase documentation", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/plan", "Switch to plan mode", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/review", "Review a pull request", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            // Bundled skills (userInvocable, no ANT-only restriction)
            new SlashCommand("/batch", "Execute large-scale changes in parallel across isolated worktrees", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/claude-api", "Build apps with the Claude API or Anthropic SDK", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/debug", "Enable debug logging and diagnose session issues", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/loop", "Run a prompt or command on a recurring interval", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/simplify", "Review changed code for reuse, quality, and efficiency", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/update-config", "Configure settings.json (hooks, permissions, env vars)", "bundled", SlashCommandKind.SKILL, "bundled")
    );

    // Codex built-in commands (GUI-relevant only; CLI-only ones like /status, /model, /quit are excluded)
    public static final List<SlashCommand> CODEX_BUILTIN = List.of(
            new SlashCommand("/compact", "Summarize conversation to free tokens", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/diff", "Show pending changes diff including untracked files", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/init", "Generate an AGENTS.md scaffold", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/plan", "Switch to plan mode", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/review", "Review working tree changes", "builtin", SlashCommandKind.BUILTIN, "builtin")
    );

    // Kimi built-in skills bundled with the CLI (userInvocable, work in GUI environment)
    public static final List<SlashCommand> KIMI_BUILTIN = List.of(
            new SlashCommand("/check-kimi-code-docs", "Answer questions about Kimi Code using the official documentation", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/update-config", "Inspect or edit kimi-code's own config", "bundled", SlashCommandKind.SKILL, "bundled"),
            new SlashCommand("/write-goal", "Help craft a well-specified /goal objective for goal mode", "bundled", SlashCommandKind.SKILL, "bundled")
    );

    // Plugin-local commands: handled by the plugin itself (see LOCAL_ACTION_RULES), never sent to the CLI.
    // Merged into every provider's command list; /new /reset /continue are hidden aliases the
    // frontend accepts when typed but does not show in the completion dropdown.
    public static final List<SlashCommand> LOCAL_COMMANDS = List.of(
            new SlashCommand("/clear", "Clear conversation and start a new session", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/new", "Start a new session (alias of /clear)", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/reset", "Reset the session (alias of /clear)", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/resume", "Resume a previous conversation", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/continue", "Resume the most recent conversation (alias of /resume)", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/model", "Select a model", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/btw", "Ask a side question in a floating panel", "builtin", SlashCommandKind.BUILTIN, "builtin"),
            new SlashCommand("/help", "Show available commands", "builtin", SlashCommandKind.BUILTIN, "builtin")
    );

    /**
     * Local action rule: which {@link LocalSlashAction} a command triggers, and for which
     * providers (null = all providers). This is the SSOT for "which slash commands the
     * plugin handles locally instead of forwarding to the CLI" — the frontend reads the
     * annotated {@code localAction} field from the command payload and only executes the
     * matching UI action; it does not keep its own command table.
     */
    private record LocalActionRule(LocalSlashAction action, Set<ProviderType> providers) {
        static LocalActionRule all(LocalSlashAction action) {
            return new LocalActionRule(action, null);
        }

        static LocalActionRule claudeOnly(LocalSlashAction action) {
            return new LocalActionRule(action, EnumSet.of(ProviderType.CLAUDE));
        }
    }

    private static final Map<String, LocalActionRule> LOCAL_ACTION_RULES = Map.of(
            "/clear", LocalActionRule.all(LocalSlashAction.NEW_SESSION),
            "/new", LocalActionRule.all(LocalSlashAction.NEW_SESSION),
            "/reset", LocalActionRule.all(LocalSlashAction.NEW_SESSION),
            "/resume", LocalActionRule.all(LocalSlashAction.OPEN_HISTORY),
            "/continue", LocalActionRule.all(LocalSlashAction.OPEN_HISTORY),
            // /plan and /context are Claude-only local commands; on Codex/OpenCode they are
            // forwarded to the CLI as plain text (intentional difference, mirrors the CLI).
            "/plan", LocalActionRule.claudeOnly(LocalSlashAction.PLAN_MODE),
            "/context", LocalActionRule.claudeOnly(LocalSlashAction.CONTEXT_USAGE),
            "/model", LocalActionRule.all(LocalSlashAction.MODEL_PICKER),
            "/btw", LocalActionRule.claudeOnly(LocalSlashAction.SIDE_QUESTION),
            "/help", LocalActionRule.all(LocalSlashAction.HELP)
    );

    /**
     * Gets the list of directories to scan for Claude skills or commands.
     * Scans from CWD upward to home directory.
     */
    public static List<SkillScanDir> getSkillScanDirs(String cwd, String type) {
        return getSkillScanDirs(cwd, type, resolveUserHome());
    }

    /**
     * Gets the list of directories to scan for Claude skills or commands with explicit home path.
     */
    static List<SkillScanDir> getSkillScanDirs(String cwd, String type, String userHome) {
        return AdditionalDirectoryResolver.getSkillScanDirs(cwd, type, userHome);
    }

    public static List<SkillScanDir> getCommandScanDirs(String cwd) {
        return getSkillScanDirs(cwd, "commands");
    }

    public static List<SkillScanDir> getSkillsScanDirs(String cwd) {
        return getSkillScanDirs(cwd, "skills");
    }

    /**
     * Gets configured additional directories for Claude scanning.
     * Reads additionalDirectoriesForClaudeMd from settings.
     */
    public static List<String> getAdditionalDirectories(String cwd) {
        return getAdditionalDirectories(cwd, resolveUserHome());
    }

    /**
     * Gets configured additional directories for Claude scanning with explicit home path.
     */
    static List<String> getAdditionalDirectories(String cwd, String userHome) {
        return AdditionalDirectoryResolver.getAdditionalDirectories(cwd, userHome);
    }

    /**
     * Returns managed directory from env or policy settings file.
     */
    public static String getManagedDirectory() {
        return getManagedDirectory(System.getenv(), AdditionalDirectoryResolver.getPolicySettingsPath());
    }

    /**
     * Returns managed directory from env or policy settings file.
     */
    static String getManagedDirectory(Map<String, String> env, Path policyPath) {
        return AdditionalDirectoryResolver.getManagedDirectory(env, policyPath);
    }

    /**
     * Scans managed skills directory.
     */
    public static List<SlashCommand> scanManagedSkills(String managedDir, String currentFilePath) {
        return ManagedSkillScanner.scanManagedSkills(managedDir, currentFilePath);
    }

    /**
     * Gets plugin paths (skills and commands) from enabled Claude Code plugins.
     */
    public static List<PluginPath> getPluginPaths(String cwd) {
        return getPluginPaths(cwd, resolveUserHome());
    }

    /**
     * Gets plugin paths from enabled Claude Code plugins with explicit home path.
     */
    static List<PluginPath> getPluginPaths(String cwd, String userHome) {
        return PluginCommandScanner.getPluginPaths(cwd, userHome);
    }

    /**
     * Matches current file against conditional path patterns.
     */
    public static boolean matchesPathPatterns(Path currentFile, List<String> patterns) {
        return SlashCommandPathPolicy.matchesPathPatterns(currentFile, patterns);
    }

    /**
     * Gets the merged slash command list for a given provider and working directory.
     */
    public static List<SlashCommand> getCommands(String provider, String cwd) {
        return getCommands(provider, cwd, null);
    }

    /**
     * Gets the merged slash command list for a given provider and working directory.
     */
    public static List<SlashCommand> getCommands(String provider, String cwd, String currentFilePath) {
        return getCommands(provider, cwd, currentFilePath, resolveUserHome());
    }

    /**
     * Gets the merged slash command list with an explicit user home (package-private for tests).
     */
    static List<SlashCommand> getCommands(String provider, String cwd, String currentFilePath, String userHome) {
        // Provider routing via ProviderType SSOT; unknown/null providers fall back to the Claude layout.
        ProviderType providerType = ProviderType.fromString(provider);

        List<SlashCommand> builtins = switch (providerType) {
            case CODEX -> CODEX_BUILTIN;
            case KIMI -> KIMI_BUILTIN;
            default -> CLAUDE_BUILTIN;
        };
        Path currentFile = SlashCommandPathPolicy.toNormalizedPath(currentFilePath);

        List<SlashCommand> globalCmdCommands;
        List<SlashCommand> globalSkillCommands;
        List<SlashCommand> localCmdCommands = List.of();
        List<SlashCommand> localSkillCommands = List.of();
        List<SlashCommand> additionalCmdCommands = List.of();
        List<SlashCommand> additionalSkillCommands = List.of();
        List<SlashCommand> managedSkillCommands = List.of();
        List<SlashCommand> pluginSkillCommands = List.of();
        List<SlashCommand> pluginCmdCommands = List.of();

        switch (providerType) {
            case CODEX -> {
                if (userHome.isEmpty()) {
                    globalCmdCommands = List.of();
                } else {
                    globalCmdCommands = PromptCommandScanner.scanPromptsAsCommands(
                            userHome + File.separator + ".codex" + File.separator + "prompts");
                }
                globalSkillCommands = List.of();
            }
            case KIMI -> {
                // Kimi CLI loads skills from .agents/skills dirs (cwd upward + user home);
                // no commands dirs and no Claude-ecosystem managed/plugin/additional scanning.
                globalCmdCommands = List.of();
                Map<String, SlashCommand> skills = new LinkedHashMap<>();
                for (SkillScanDir dir : CodexSkillService.getAgentSkillsScanDirs(cwd, userHome)) {
                    for (SlashCommand cmd : scanSkillsAsCommands(
                            dir.path(), dir.scope(), null, currentFile, dir.scope())) {
                        skills.putIfAbsent(cmd.name(), cmd);
                    }
                }
                globalSkillCommands = new ArrayList<>(skills.values());
            }
            default -> {
                if (userHome.isEmpty()) {
                    globalCmdCommands = List.of();
                    globalSkillCommands = List.of();
                } else {
                    String claudeDir = userHome + File.separator + ".claude";
                    globalCmdCommands = scanCommandsAsCommands(
                            claudeDir + File.separator + "commands", "user");
                    globalSkillCommands = scanSkillsAsCommands(
                            claudeDir + File.separator + "skills", "user", null, currentFile, "user");
                }

                if (cwd != null && !cwd.isEmpty()) {
                    List<SkillScanDir> cmdDirs = getCommandScanDirs(cwd);
                    List<SkillScanDir> skillDirs = getSkillsScanDirs(cwd);

                    localCmdCommands = scanCommandsFromDirs(cmdDirs, "local");
                    localSkillCommands = scanSkillsFromDirs(skillDirs, "local", null, currentFile);

                    List<String> additionalDirs = getAdditionalDirectories(cwd, userHome);
                    additionalCmdCommands = scanAdditionalCommands(additionalDirs);
                    additionalSkillCommands = scanAdditionalSkills(additionalDirs, currentFile);
                }

                managedSkillCommands = ManagedSkillScanner.scanManagedSkills(getManagedDirectory(), currentFilePath);
                List<PluginPath> allPluginPaths = PluginCommandScanner.getPluginPaths(cwd, userHome);
                pluginSkillCommands = PluginCommandScanner.scanPluginSkills(allPluginPaths, currentFilePath);
                pluginCmdCommands = PluginCommandScanner.scanPluginCommands(allPluginPaths);
            }
        }

        List<SlashCommand> merged = mergeCommandsInOrder(
                builtins,
                LOCAL_COMMANDS,
                localCmdCommands,
                localSkillCommands,
                additionalCmdCommands,
                additionalSkillCommands,
                managedSkillCommands,
                globalCmdCommands,
                globalSkillCommands,
                pluginCmdCommands,
                pluginSkillCommands
        );
        return annotateLocalActions(merged, providerType);
    }

    /**
     * Annotates commands with their local action per LOCAL_ACTION_RULES for the given provider.
     * Commands without a matching rule (or not applicable to the provider) keep localAction = null
     * and are forwarded to the CLI as plain prompt text by the frontend.
     */
    static List<SlashCommand> annotateLocalActions(List<SlashCommand> commands, ProviderType provider) {
        List<SlashCommand> annotated = new ArrayList<>(commands.size());
        for (SlashCommand cmd : commands) {
            LocalActionRule rule = LOCAL_ACTION_RULES.get(cmd.name());
            if (rule != null && (rule.providers() == null || rule.providers().contains(provider))) {
                annotated.add(cmd.withLocalAction(rule.action().value()));
            } else {
                annotated.add(cmd);
            }
        }
        return annotated;
    }

    /**
     * Serializes a command list to JSON array format.
     */
    public static String toJson(List<SlashCommand> commands) {
        JsonArray array = new JsonArray();
        for (SlashCommand cmd : commands) {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", cmd.name());
            obj.addProperty("description", cmd.description());
            if (cmd.source() != null && !cmd.source().isEmpty()) {
                obj.addProperty("source", cmd.source());
            }
            if (cmd.localAction() != null && !cmd.localAction().isEmpty()) {
                obj.addProperty("localAction", cmd.localAction());
            }
            array.add(obj);
        }
        return GsonHolder.GSON.toJson(array);
    }

    /**
     * Gets Codex skills as $-prefixed commands for autocomplete.
     */
    public static List<SlashCommand> getCodexSkills(String cwd) {
        JsonObject allSkills = CodexSkillService.getAllSkills(cwd);

        Map<String, SlashCommand> merged = new LinkedHashMap<>();
        for (String scope : new String[]{"user", "repo"}) {
            JsonObject scopeSkills = allSkills.getAsJsonObject(scope);
            if (scopeSkills == null) {
                continue;
            }

            for (String key : scopeSkills.keySet()) {
                JsonObject skill = scopeSkills.getAsJsonObject(key);

                if (skill.has("enabled") && !skill.get("enabled").getAsBoolean()) {
                    continue;
                }
                if (skill.has("userInvocable") && !skill.get("userInvocable").getAsBoolean()) {
                    continue;
                }

                String name = skill.has("name") ? skill.get("name").getAsString() : "";
                String desc = skill.has("description") ? skill.get("description").getAsString() : "";
                if (!name.isEmpty()) {
                    merged.put("$" + name, new SlashCommand("$" + name, desc, "codex-skill", SlashCommandKind.SKILL, scope));
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    /**
     * Scans multiple skill directories and returns aggregated slash commands.
     * Child directories keep precedence over parent directories.
     */
    private static List<SlashCommand> scanSkillsFromDirs(
            List<SkillScanDir> scanDirs,
            String source,
            String namespacePrefix,
            Path currentFilePath
    ) {
        Map<String, SlashCommand> merged = new LinkedHashMap<>();
        for (SkillScanDir scanDir : scanDirs) {
            List<SlashCommand> commands = scanSkillsAsCommands(
                    scanDir.path(), source, namespacePrefix, currentFilePath, scanDir.scope());
            for (SlashCommand cmd : commands) {
                merged.putIfAbsent(cmd.name(), cmd);
            }
        }
        return new ArrayList<>(merged.values());
    }

    /**
     * Scans multiple command directories and returns aggregated slash commands.
     * Child directories keep precedence over parent directories.
     */
    private static List<SlashCommand> scanCommandsFromDirs(List<SkillScanDir> scanDirs, String source) {
        Map<String, SlashCommand> merged = new LinkedHashMap<>();
        for (SkillScanDir scanDir : scanDirs) {
            List<SlashCommand> commands = scanCommandsAsCommands(scanDir.path(), source);
            for (SlashCommand cmd : commands) {
                merged.putIfAbsent(cmd.name(), cmd);
            }
        }
        return new ArrayList<>(merged.values());
    }

    /**
     * Scans additional directories for skills.
     */
    private static List<SlashCommand> scanAdditionalSkills(List<String> additionalDirs, Path currentFilePath) {
        List<SkillScanDir> dirs = new ArrayList<>();
        for (String dir : additionalDirs) {
            Path path = Paths.get(dir).toAbsolutePath().normalize();
            Path candidate = path.resolve(".claude").resolve("skills");
            if (Files.isDirectory(candidate)) {
                dirs.add(new SkillScanDir(candidate.toString(), "additional"));
            }
        }
        return scanSkillsFromDirs(dirs, "additional", null, currentFilePath);
    }

    /**
     * Scans additional directories for commands.
     */
    private static List<SlashCommand> scanAdditionalCommands(List<String> additionalDirs) {
        List<SkillScanDir> dirs = new ArrayList<>();
        for (String dir : additionalDirs) {
            Path path = Paths.get(dir).toAbsolutePath().normalize();
            Path candidate = path.resolve(".claude").resolve("commands");
            if (Files.isDirectory(candidate)) {
                dirs.add(new SkillScanDir(candidate.toString(), "additional"));
            }
        }
        return scanCommandsFromDirs(dirs, "additional");
    }

    /**
     * Scans a skills directory for valid skill subdirectories and converts them to slash commands.
     * Skips plain files and hidden directories.
     * <p>
     * Package-private: intentionally shared with {@link ManagedSkillScanner} and
     * {@link PluginCommandScanner} which delegate skill scanning back to this central method.
     */
    static List<SlashCommand> scanSkillsAsCommands(
            String dirPath,
            String source,
            String namespacePrefix,
            Path currentFilePath
    ) {
        return scanSkillsAsCommands(dirPath, source, namespacePrefix, currentFilePath, source);
    }

    static List<SlashCommand> scanSkillsAsCommands(
            String dirPath,
            String source,
            String namespacePrefix,
            Path currentFilePath,
            String scope
    ) {
        if (dirPath == null || dirPath.isEmpty()) {
            return List.of();
        }
        File dir = new File(dirPath);
        if (!dir.isDirectory()) {
            return List.of();
        }

        File[] entries = dir.listFiles();
        if (entries == null) {
            return List.of();
        }

        List<SlashCommand> commands = new ArrayList<>();
        for (File entry : entries) {
            if (!entry.isDirectory() || entry.getName().startsWith(".")) {
                continue;
            }

            SkillFrontmatterParser.SkillMetadata metadata =
                    SkillFrontmatterParser.parse(entry.toPath());
            if (metadata == null) {
                LOG.debug("Skipping skill directory with invalid metadata: " + entry.getName());
                continue;
            }

            if (!metadata.userInvocable()) {
                continue;
            }

            if (!ConditionalSkillFilter.filter(metadata, currentFilePath)) {
                continue;
            }

            String commandName = namespacePrefix != null && !namespacePrefix.isEmpty()
                    ? "/" + namespacePrefix + ":" + metadata.name()
                    : "/" + metadata.name();
            String commandSource = source;
            if ("plugin".equals(source) && namespacePrefix != null && !namespacePrefix.isEmpty()) {
                commandSource = "plugin:" + namespacePrefix;
            }

            commands.add(new SlashCommand(commandName, metadata.description(), commandSource, SlashCommandKind.SKILL, scope));
        }
        return commands;
    }

    /**
     * Scans a commands directory recursively for .md files and converts them to slash commands.
     * <p>
     * Package-private: intentionally shared with {@link PluginCommandScanner}
     * which delegates command scanning back to this central method.
     */
    static List<SlashCommand> scanCommandsAsCommands(String dirPath, String source) {
        if (dirPath == null || dirPath.isEmpty()) {
            return List.of();
        }
        Path baseDir = Paths.get(dirPath).toAbsolutePath().normalize();
        if (!Files.isDirectory(baseDir)) {
            return List.of();
        }

        List<SlashCommand> commands = new ArrayList<>();
        scanCommandsRecursive(baseDir.toFile(), baseDir, source, commands, 0);
        return commands;
    }

    // Max recursion depth for command directory scanning to prevent runaway traversal.
    private static final int MAX_COMMAND_SCAN_DEPTH = 10;

    /**
     * Recursively scans a directory for command .md files.
     */
    private static void scanCommandsRecursive(
            File dir,
            Path baseDir,
            String source,
            List<SlashCommand> commands,
            int depth
    ) {
        if (depth > MAX_COMMAND_SCAN_DEPTH) {
            LOG.warn("Max command scan depth exceeded, skipping: " + dir);
            return;
        }
        File[] entries = dir.listFiles();
        if (entries == null) {
            return;
        }

        boolean hasSkillMd = false;
        for (File entry : entries) {
            if (entry.isFile() && "skill.md".equalsIgnoreCase(entry.getName())) {
                hasSkillMd = true;
                break;
            }
        }

        for (File entry : entries) {
            if (entry.getName().startsWith(".")) {
                continue;
            }

            if (entry.isFile() && entry.getName().toLowerCase().endsWith(".md")) {
                String namespace = deriveCommandNamespace(entry, baseDir);
                SlashCommand cmd = parseCommandFile(entry, namespace, source);
                if (cmd != null) {
                    commands.add(cmd);
                }
            } else if (entry.isDirectory() && !hasSkillMd) {
                scanCommandsRecursive(entry, baseDir, source, commands, depth + 1);
            }
        }
    }

    /**
     * Derives the colon-separated namespace from a command file's relative path.
     */
    private static String deriveCommandNamespace(File mdFile, Path baseDir) {
        Path parent = mdFile.getParentFile().toPath().toAbsolutePath().normalize();
        Path base = baseDir.toAbsolutePath().normalize();
        if (parent.equals(base)) {
            return null;
        }
        Path relative = base.relativize(parent);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < relative.getNameCount(); i++) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(relative.getName(i));
        }
        return !sb.isEmpty() ? sb.toString() : null;
    }

    /**
     * Parses a single command .md file to extract name and description from frontmatter.
     */
    private static SlashCommand parseCommandFile(File mdFile, String namespace, String source) {
        String baseName = mdFile.getName().replaceFirst("\\.md$", "");
        String commandName = namespace != null
                ? "/" + namespace + ":" + baseName
                : "/" + baseName;

        String description = SlashCommandJsonReader.extractCommandDescription(mdFile.toPath());
        if (description == null) {
            description = "";
        }

        return new SlashCommand(commandName, description, source);
    }

    private static String resolveUserHome() {
        String home = PlatformUtils.getHomeDirectory();
        return home != null ? home : "";
    }

    @SafeVarargs
    static List<SlashCommand> mergeCommandsInOrder(List<SlashCommand>... commandSources) {
        Map<String, SlashCommand> merged = new LinkedHashMap<>();
        for (List<SlashCommand> source : commandSources) {
            if (source == null) {
                continue;
            }
            for (SlashCommand cmd : source) {
                merged.put(cmd.name(), cmd);
            }
        }
        return new ArrayList<>(merged.values());
    }
}
