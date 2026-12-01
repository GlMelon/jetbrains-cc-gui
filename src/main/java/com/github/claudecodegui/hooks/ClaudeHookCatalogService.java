package com.github.claudecodegui.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Claude Code hook 发现与可操作面报告(移植上游 {@code HookCatalogService} 的 Claude 侧;
 * 有意差异:Codex TOML/hooks.json hooks 为上游 0.163+ 特性,本地切片暂不纳管,
 * 后续按需扩展)。settings 来源三处:全局 {@code settings.json}(跟随
 * {@code ClaudeConfigDir})、项目 {@code .claude/settings.json} 与
 * {@code settings.local.json}。未知 schema / 损坏配置 / 不可写位置以 validationIssues
 * 呈现,UI 不得据此暗示可安全编辑或启停。命令预览经密钥脱敏。
 */
public final class ClaudeHookCatalogService {

    private static final Logger LOG = Logger.getInstance(ClaudeHookCatalogService.class);
    private static final int MAX_DEPTH = 4;
    private static final long MAX_PREVIEW_BYTES = 128L * 1024L;
    static final String CLAUDE_MANAGED_TOGGLE_MODE = "ccgui-managed";
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(\\b(?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|password|authorization|credential)"
                    + "[\\w-]*\\s*(?::|=|\\\\u003d)\\s*)[^\\r\\n,;]+");
    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)(\\bBearer\\s+)[A-Za-z0-9._~+/=-]+");
    private static final Pattern SENSITIVE_FIELD_NAME = Pattern.compile(
            "(?i).*(?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|password|authorization|credential).*");
    private static final Set<String> KNOWN_HOOK_FIELDS = Set.of("type", "command", "matcher", "hooks");

    private final Path userHome;
    private final Path claudeDir;

    public ClaudeHookCatalogService(Path userHome, Path claudeDir) {
        this.userHome = userHome.toAbsolutePath().normalize();
        this.claudeDir = claudeDir.toAbsolutePath().normalize();
    }

    /** 扫描项目根下的全部受支持位置(项目根为 null 时只扫全局)。 */
    public JsonObject scan(String projectRoot) {
        Path project = normalizeProjectRoot(projectRoot);
        JsonArray items = new JsonArray();
        JsonArray sources = new JsonArray();
        JsonArray capabilities = new JsonArray();
        capabilities.add(capability());

        scanClaudeSettings(claudeDir.resolve("settings.json"), "GLOBAL", items, sources);
        if (project != null) {
            Path claudeProjectDir = project.resolve(".claude");
            scanClaudeSettings(claudeProjectDir.resolve("settings.json"), "PROJECT", items, sources);
            scanClaudeSettings(claudeProjectDir.resolve("settings.local.json"), "PROJECT_LOCAL", items, sources);
        }

        JsonObject result = new JsonObject();
        result.addProperty("schemaVersion", 1);
        result.add("items", items);
        result.add("sources", sources);
        result.add("capabilities", capabilities);
        result.addProperty("readOnly", false);
        return result;
    }

    private void scanClaudeSettings(Path settingsPath, String scope, JsonArray items, JsonArray sources) {
        JsonObject source = source(scope, settingsPath);
        sources.add(source);
        collectDisabledClaudeHooks(settingsPath, scope, items, source);
        if (!Files.isRegularFile(settingsPath)) {
            return;
        }
        try {
            if (Files.size(settingsPath) > MAX_PREVIEW_BYTES) {
                addSourceIssue(source, "SOURCE_TOO_LARGE");
                return;
            }
            JsonElement root = JsonParser.parseString(Files.readString(settingsPath, StandardCharsets.UTF_8));
            if (!root.isJsonObject()) {
                addSourceIssue(source, "SETTINGS_NOT_OBJECT");
                return;
            }
            JsonElement hooks = root.getAsJsonObject().get("hooks");
            if (hooks == null || hooks.isJsonNull()) {
                return;
            }
            if (!hooks.isJsonObject()) {
                addSourceIssue(source, "HOOKS_NOT_OBJECT");
                return;
            }
            for (String event : hooks.getAsJsonObject().keySet()) {
                collectClaudeHookValue(hooks.getAsJsonObject().get(event), event, settingsPath, scope,
                        items, source, 0, event);
            }
        } catch (Exception e) {
            addSourceIssue(source, "INVALID_JSON");
            LOG.debug("[HookCatalog] Failed to parse Claude settings: " + settingsPath, e);
        } finally {
            if (!source.getAsJsonArray("validationIssues").isEmpty()) {
                for (JsonElement value : items) {
                    JsonObject item = value.getAsJsonObject();
                    if (settingsPath.toAbsolutePath().normalize().toString().equals(stringValue(item, "rawLocation"))) {
                        item.addProperty("managedToggleSupported", false);
                    }
                }
            }
        }
    }

    private void collectClaudeHookValue(JsonElement value, String event, Path settingsPath, String scope,
                                        JsonArray items, JsonObject source, int depth, String managedKey) {
        if (depth > MAX_DEPTH || value == null || value.isJsonNull()) {
            return;
        }
        if (value.isJsonArray()) {
            for (int i = 0; i < value.getAsJsonArray().size(); i++) {
                collectClaudeHookValue(value.getAsJsonArray().get(i), event, settingsPath, scope,
                        items, source, depth + 1, managedKey + "/" + i);
            }
            return;
        }
        if (!value.isJsonObject()) {
            addSourceIssue(source, "HOOK_ENTRY_NOT_OBJECT");
            return;
        }
        JsonObject object = value.getAsJsonObject();
        JsonElement nested = object.get("hooks");
        if (nested != null && !nested.isJsonNull()) {
            String matcher = primitiveString(object, "matcher");
            if (nested.isJsonArray()) {
                for (int i = 0; i < nested.getAsJsonArray().size(); i++) {
                    collectClaudeHookObject(nested.getAsJsonArray().get(i), event, matcher, settingsPath, scope,
                            items, source, depth + 1, managedKey + "/hooks/" + i);
                }
            } else {
                collectClaudeHookObject(nested, event, matcher, settingsPath, scope, items, source, depth + 1,
                        managedKey + "/hooks");
            }
            return;
        }
        collectClaudeHookObject(object, event, primitiveString(object, "matcher"), settingsPath, scope,
                items, source, depth, managedKey);
    }

    private void collectClaudeHookObject(JsonElement value, String event, String matcher, Path settingsPath,
                                         String scope, JsonArray items, JsonObject source, int depth,
                                         String managedKey) {
        if (value == null || !value.isJsonObject() || depth > MAX_DEPTH) {
            addSourceIssue(source, "HOOK_ENTRY_NOT_OBJECT");
            return;
        }
        JsonObject object = value.getAsJsonObject();
        String command = primitiveString(object, "command");
        JsonArray issues = new JsonArray();
        if (("command".equals(primitiveString(object, "type")) || !object.has("type"))
                && (command == null || command.isBlank())) {
            issues.add("COMMAND_MISSING");
        }
        if (!object.has("type")) {
            issues.add("TYPE_MISSING");
        }
        JsonObject item = baseItem(scope, event, settingsPath, command, matcher, source.get("revision").getAsString());
        item.addProperty("sourceId", item.get("sourceId").getAsString() + "-" + shortHash(managedKey));
        item.addProperty("managedKey", managedKey);
        // Claude Code 无 per-hook enabled 字段;启停状态由本插件独立管理(状态库)
        item.addProperty("enabled", true);
        item.addProperty("toggleSupported", false);
        item.addProperty("managedToggleSupported", editable(settingsPath));
        item.addProperty("toggleMode", CLAUDE_MANAGED_TOGGLE_MODE);
        item.addProperty("format", "claude-settings-json");
        item.add("validationIssues", issues);
        item.add("extensions", unknownFields(object));
        item.addProperty("rawPreview", sanitizePreview(item.get("command").getAsString().isEmpty()
                ? GSON_COMPACT.toJson(object) : command));
        items.add(item);
    }

    private void collectDisabledClaudeHooks(Path settingsPath, String scope, JsonArray items, JsonObject source) {
        JsonArray entries;
        try {
            entries = new ClaudeHookToggleStateStore(userHome, settingsPath.getParent()).readStrict()
                    .getAsJsonArray("disabledClaude");
        } catch (IOException e) {
            addSourceIssue(source, "TOGGLE_STATE_INVALID");
            return;
        }
        String location = settingsPath.toAbsolutePath().normalize().toString();
        String revision = source.get("revision").getAsString();
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject entry = element.getAsJsonObject();
            if (!location.equals(stringValue(entry, "location"))) {
                continue;
            }
            JsonObject hook = entry.getAsJsonObject("hook");
            if (hook == null) {
                continue;
            }
            String command = primitiveString(hook, "command");
            JsonObject item = baseItem(scope, stringValue(entry, "event"), settingsPath, command,
                    stringValue(entry, "matcher"), revision);
            item.addProperty("sourceId", stringValue(entry, "sourceId"));
            if (entry.has("managedKey")) {
                item.addProperty("managedKey", stringValue(entry, "managedKey"));
            }
            item.addProperty("enabled", false);
            item.addProperty("toggleSupported", false);
            item.addProperty("managedToggleSupported", editable(settingsPath));
            item.addProperty("toggleMode", CLAUDE_MANAGED_TOGGLE_MODE);
            item.addProperty("toggleReason", "CCGUI_MANAGED_TOGGLE");
            item.addProperty("revision", revision);
            item.addProperty("format", "claude-settings-json");
            item.add("validationIssues", new JsonArray());
            item.add("extensions", unknownFields(hook));
            item.addProperty("rawPreview", sanitizePreview(GSON_COMPACT.toJson(hook)));
            items.add(item);
        }
    }

    // ── item / source 构造与工具 ─────────────────────────────────────────────

    private static final com.google.gson.Gson GSON_COMPACT = new com.google.gson.Gson();

    private JsonObject source(String scope, Path path) {
        JsonObject source = new JsonObject();
        source.addProperty("provider", "claude");
        source.addProperty("scope", scope);
        source.addProperty("location", path.toAbsolutePath().normalize().toString());
        source.addProperty("format", "settings-json");
        source.addProperty("exists", Files.exists(path));
        source.addProperty("readOnly", !editable(path));
        source.addProperty("revision", revision(path));
        addLastModified(source, path);
        source.add("validationIssues", new JsonArray());
        return source;
    }

    private JsonObject baseItem(String scope, String event, Path location, String command, String matcher,
                                String sourceRevision) {
        JsonObject item = new JsonObject();
        item.addProperty("sourceId", "claude-" + scope.toLowerCase() + "-" + shortHash(
                location.toAbsolutePath().normalize() + "|" + event + "|" + (command == null ? "" : command)));
        item.addProperty("provider", "claude");
        item.addProperty("scope", scope);
        item.addProperty("event", event);
        if (matcher != null && !matcher.isBlank()) {
            item.addProperty("matcher", matcher);
        }
        item.addProperty("command", command == null ? "" : sanitizePreview(command));
        item.addProperty("rawLocation", location.toAbsolutePath().normalize().toString());
        item.addProperty("schemaVersion", 1);
        item.addProperty("revision", sourceRevision);
        addLastModified(item, location);
        item.addProperty("editSupported", editable(location));
        if (!editable(location)) {
            item.addProperty("readOnlyReason", Files.isSymbolicLink(location)
                    ? "LINKED_SOURCE_READ_ONLY" : "HOOK_SOURCE_UNAVAILABLE");
        }
        item.add("extensions", new JsonObject());
        return item;
    }

    private static JsonObject capability() {
        JsonObject capability = new JsonObject();
        capability.addProperty("provider", "claude");
        capability.addProperty("format", "settings-json");
        capability.addProperty("edit", true);
        capability.addProperty("nativeToggle", false);
        capability.addProperty("managedToggle", true);
        capability.addProperty("reason", "CLAUDE_MANAGED_TOGGLE_SUPPORTED");
        capability.addProperty("confidence", "UNVERIFIED");
        return capability;
    }

    private static void addLastModified(JsonObject target, Path path) {
        try {
            target.addProperty("lastModified", Files.getLastModifiedTime(path).toMillis());
        } catch (IOException ignored) {
            // 时间不可得时不写字段
        }
    }

    private static boolean editable(Path path) {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path);
    }

    private static JsonObject unknownFields(JsonObject object) {
        JsonObject extensions = new JsonObject();
        for (String key : object.keySet()) {
            if (!KNOWN_HOOK_FIELDS.contains(key)) {
                extensions.add(key, sanitizeExtensionValue(key, object.get(key)));
            }
        }
        return extensions;
    }

    /** 扩展字段脱敏(上游同款):敏感键名整体替换,嵌套递归,字符串值经密钥正则脱敏。 */
    private static JsonElement sanitizeExtensionValue(String field, JsonElement value) {
        if (SENSITIVE_FIELD_NAME.matcher(field).matches()) {
            return new JsonPrimitive("<redacted>");
        }
        if (value.isJsonObject()) {
            JsonObject sanitized = new JsonObject();
            for (String key : value.getAsJsonObject().keySet()) {
                sanitized.add(key, sanitizeExtensionValue(key, value.getAsJsonObject().get(key)));
            }
            return sanitized;
        }
        if (value.isJsonArray()) {
            JsonArray sanitized = new JsonArray();
            for (JsonElement element : value.getAsJsonArray()) {
                sanitized.add(sanitizeExtensionValue("", element));
            }
            return sanitized;
        }
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            return new JsonPrimitive(sanitizePreview(value.getAsString()));
        }
        return value.deepCopy();
    }

    private static String sanitizePreview(String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String sanitized = SECRET_ASSIGNMENT.matcher(value).replaceAll("$1<redacted>");
        return BEARER_TOKEN.matcher(sanitized).replaceAll("$1<redacted>");
    }

    private static void addSourceIssue(JsonObject source, String issue) {
        source.getAsJsonArray("validationIssues").add(issue);
    }

    static String revision(Path path) {
        try {
            if (Files.isRegularFile(path)) {
                return HookSourceRevision.read(path);
            }
            if (Files.exists(path)) {
                return "directory:" + Files.getLastModifiedTime(path).toMillis();
            }
        } catch (IOException ignored) {
            // 路径仍需上报;缺失 revision 阻断后续写入
        }
        return "missing";
    }

    static String shortHash(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                result.append(String.format("%02x", digest[i]));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static Path normalizeProjectRoot(String projectRoot) {
        if (projectRoot == null || projectRoot.isBlank()) {
            return null;
        }
        try {
            return Paths.get(projectRoot).toAbsolutePath().normalize();
        } catch (Exception e) {
            return null;
        }
    }

    static String stringValue(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    static String primitiveString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }
}
