package com.github.claudecodegui.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Claude hook 可逆启停(移植上游 {@code HookToggleService} 的 Claude 侧)。
 * 语义:禁用 = 从 settings.json 的 hooks 树中摘除该 hook(含 matcher 包装容器
 * 的簿记),原文与位置索引持久化到插件私有状态库;启用 = 校验冲突后按记录的
 * 原始顺序回插。全部写入经文件锁 + 修订守卫 + 备份 + 原子替换,状态库写失败
 * 自动回滚文件。项目级 {@code settings.json}(团队共享)禁用需显式确认。
 */
public final class ClaudeHookToggleService {

    private static final Logger LOG = Logger.getInstance(ClaudeHookToggleService.class);
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("[\\u0000-\\u001f]");
    /** 内容级控制字符(排除 TAB/LF/CR——JSON 排版必需);location 校验用全量 CONTROL_CHARACTERS。 */
    private static final Pattern SOURCE_CONTROL_CHARACTERS =
            Pattern.compile("[\\u0000\\u0008\\u000b\\u000c\\u000e-\\u001f]");
    private static final long MAX_SOURCE_BYTES = 128L * 1024L;
    private static final String MANAGED_TOGGLE = "ccgui-managed";

    private final Path userHome;
    private final Path claudeDir;

    public ClaudeHookToggleService(Path userHome, Path claudeDir) {
        this.userHome = userHome.toAbsolutePath().normalize();
        this.claudeDir = claudeDir.toAbsolutePath().normalize();
    }

    /**
     * 启停入口。请求字段:{@code provider:"claude", location, expectedRevision,
     * enabled:boolean, sourceId, scope, managedKey?, requestId?, confirmSharedChange?}。
     * 返回 {success, errorCode?} + 成功时 {location, sourceId, enabled, revision, lastModified}。
     */
    public JsonObject toggle(String projectRoot, JsonObject request) {
        try {
            String provider = requiredString(request, "provider");
            if (!"claude".equals(provider)) {
                return failure(request, "UNSUPPORTED_HOOK_PROVIDER");
            }
            String location = requiredString(request, "location");
            requiredString(request, "expectedRevision");
            if (!request.has("enabled") || !request.get("enabled").isJsonPrimitive()
                    || !request.get("enabled").getAsJsonPrimitive().isBoolean()) {
                return failure(request, "INVALID_REQUEST");
            }
            boolean enabled = request.get("enabled").getAsBoolean();
            Path project = normalizeProject(projectRoot);
            Path target = validateClaudeTarget(project, location);
            if (target == null) {
                return failure(request, "INVALID_HOOK_PATH");
            }
            return withLock(target.getParent(), request, () -> toggleClaude(project, request, target, enabled));
        } catch (RuntimeException e) {
            LOG.warn("[HookToggle] Invalid toggle request", e);
            return failure(request, "INVALID_REQUEST");
        }
    }

    private JsonObject toggleClaude(Path project, JsonObject request, Path target, boolean enabled) {
        if (project != null && target.equals(project.resolve(".claude/settings.json"))
                && (!request.has("confirmSharedChange") || !request.get("confirmSharedChange").isJsonPrimitive()
                || !request.get("confirmSharedChange").getAsBoolean())) {
            return failure(request, "HOOK_SHARED_CONFIRMATION_REQUIRED");
        }
        String sourceId = requiredString(request, "sourceId");
        String scope = requiredString(request, "scope");
        try {
            if (Files.size(target) > MAX_SOURCE_BYTES) {
                return failure(request, "SOURCE_TOO_LARGE");
            }
            String original = Files.readString(target, StandardCharsets.UTF_8);
            String expectedRevision = requiredString(request, "expectedRevision");
            if (!ClaudeHookCatalogService.revision(target).equals(expectedRevision)) {
                return failure(request, "HOOK_REVISION_CONFLICT");
            }
            JsonObject root = JsonParser.parseString(original).getAsJsonObject();
            if (root.has("hooks") && !root.get("hooks").isJsonNull() && !root.get("hooks").isJsonObject()) {
                return failure(request, "HOOKS_NOT_OBJECT");
            }
            ClaudeHookToggleStateStore store = new ClaudeHookToggleStateStore(userHome, target.getParent());
            JsonObject state = store.readStrict();
            JsonArray disabled = state.getAsJsonArray("disabledClaude");
            JsonObject mutation;
            if (enabled) {
                JsonObject entry = findDisabledClaude(disabled, target, sourceId);
                if (entry == null) {
                    return failure(request, "HOOK_NOT_DISABLED");
                }
                JsonElement events = root.has("hooks") && root.get("hooks").isJsonObject()
                        ? root.getAsJsonObject("hooks").get(entry.get("event").getAsString()) : null;
                if (events != null && !events.isJsonArray()) {
                    return failure(request, "HOOK_RESTORE_CONFLICT");
                }
                if (containsClaudeHook(root, entry)) {
                    if (entry.get("wrapped").getAsBoolean() && events != null) {
                        int parentIndex = restoredEventIndex(disabled, entry, entry.get("parentIndex").getAsInt());
                        JsonArray groups = events.getAsJsonArray();
                        if (parentIndex >= 0 && parentIndex < groups.size() && groups.get(parentIndex).isJsonObject()
                                && matchesContainer(groups.get(parentIndex).getAsJsonObject(), entry)) {
                            markContainerPresent(disabled, entry, true);
                        }
                    }
                    disabled.remove(entry);
                    store.write(state);
                    JsonObject present = success();
                    present.addProperty("sourceId", sourceId);
                    present.addProperty("location", target.toString());
                    present.addProperty("enabled", true);
                    present.addProperty("statusCode", "HOOK_ALREADY_PRESENT");
                    present.addProperty("revision", expectedRevision);
                    attachRequestId(present, request);
                    return present;
                }
                if (!restoreClaudeHook(root, entry, disabled)) {
                    return failure(request, "HOOK_RESTORE_CONFLICT");
                }
                mutation = writeGuarded(target, expectedRevision,
                        HookJsonSource.replaceHooks(original, root.getAsJsonObject("hooks")));
                if (!mutation.get("success").getAsBoolean()) {
                    return mutation;
                }
                disabled.remove(entry);
                try {
                    store.write(state);
                } catch (IOException e) {
                    rollback(target, mutation, original);
                    return failure(request, "HOOK_STATE_WRITE_FAILED");
                }
            } else {
                if (findDisabledClaude(disabled, target, sourceId) != null) {
                    return failure(request, "HOOK_ALREADY_DISABLED");
                }
                HookMatch match = findClaudeHook(root, sourceId, scope, target, request);
                if (match == null) {
                    return failure(request, "HOOK_NOT_FOUND");
                }
                JsonObject entry = new JsonObject();
                entry.addProperty("sourceId", "claude-disabled-" + UUID.randomUUID());
                entry.addProperty("originalSourceId", sourceId);
                if (request.has("managedKey")) {
                    entry.addProperty("managedKey", request.get("managedKey").getAsString());
                }
                entry.addProperty("location", target.toString());
                entry.addProperty("event", match.event());
                if (match.matcher() != null) {
                    entry.addProperty("matcher", match.matcher());
                }
                entry.addProperty("wrapped", match.wrapped());
                entry.addProperty("index", match.index());
                entry.addProperty("parentIndex",
                        match.wrapped() ? originalEventIndex(disabled, entry, match.parentIndex()) : -1);
                entry.addProperty("orderIndex", match.wrapped()
                        ? originalOrderIndex(disabled, entry)
                        : originalEventIndex(disabled, entry, match.index()));
                entry.add("hook", match.hook().deepCopy());
                if (match.wrapped()) {
                    JsonObject container = root.getAsJsonObject("hooks").getAsJsonArray(match.event())
                            .get(match.parentIndex()).getAsJsonObject().deepCopy();
                    container.remove("hooks");
                    entry.add("container", container);
                    entry.addProperty("containerRemoved", match.parent().size() == 1);
                    if (match.parent().size() == 1) {
                        markContainerPresent(disabled, entry, false);
                    }
                }
                removeClaudeHook(root, match);
                mutation = writeGuarded(target, expectedRevision,
                        HookJsonSource.replaceHooks(original, root.getAsJsonObject("hooks")));
                if (!mutation.get("success").getAsBoolean()) {
                    return mutation;
                }
                disabled.add(entry);
                try {
                    store.write(state);
                } catch (IOException e) {
                    rollback(target, mutation, original);
                    return failure(request, "HOOK_STATE_WRITE_FAILED");
                }
            }
            JsonObject result = success();
            result.addProperty("location", target.toString());
            result.addProperty("sourceId", sourceId);
            attachRequestId(result, request);
            result.addProperty("enabled", enabled);
            result.addProperty("toggleMode", MANAGED_TOGGLE);
            result.addProperty("revision", mutation.get("revision").getAsString());
            return result;
        } catch (IOException | RuntimeException e) {
            LOG.warn("[HookToggle] Failed to toggle Claude hook: " + target, e);
            return failure(request, "HOOK_TOGGLE_FAILED");
        }
    }

    // ── 守卫写入(锁 + 修订 + 备份 + 原子替换) ──────────────────────────────

    private JsonObject writeGuarded(Path target, String expectedRevision, String content) {
        try {
            if (content.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES) {
                return failure("SOURCE_TOO_LARGE");
            }
            if (SOURCE_CONTROL_CHARACTERS.matcher(content).find()) {
                return failure("CONTROL_CHARACTER_IN_SOURCE");
            }
            JsonParser.parseString(content);
            Path backupDirectory = HookLocalStorage.directory(userHome, "backups", target);
            HookLocalStorage.prepare(userHome, backupDirectory);
            Path lockPath = backupDirectory.resolve(".ccgui-hooks.lock");
            try (HookLocalStorage.SourceLock ignored = HookLocalStorage.tryLock(lockPath)) {
                if (ignored == null) {
                    return failure("HOOK_FILE_LOCKED");
                }
                if (!ClaudeHookCatalogService.revision(target).equals(expectedRevision)) {
                    return failure("HOOK_REVISION_CONFLICT");
                }
                createBackup(backupDirectory, target);
                replaceAtomically(target, content);
                pruneBackups(backupDirectory);
                JsonObject result = success();
                result.addProperty("location", target.toString());
                result.addProperty("revision", ClaudeHookCatalogService.revision(target));
                result.addProperty("lastModified", Files.getLastModifiedTime(target).toMillis());
                return result;
            }
        } catch (IOException e) {
            LOG.warn("[HookToggle] Failed to write hook settings", e);
            return failure("WRITE_FAILED");
        }
    }

    private void rollback(Path target, JsonObject mutation, String original) {
        if (!mutation.has("revision")) {
            return;
        }
        try {
            writeGuarded(target, mutation.get("revision").getAsString(), original);
        } catch (RuntimeException ignored) {
            // 自动回滚失败时备份仍可用
        }
    }

    private void createBackup(Path backupDirectory, Path target) throws IOException {
        String name = System.currentTimeMillis() + "-" + UUID.randomUUID()
                + "-" + target.getFileName() + ".bak";
        Path backup = backupDirectory.resolve(name);
        Files.copy(target, backup);
        HookLocalStorage.restrictFile(backup);
    }

    private static void replaceAtomically(Path target, String content) throws IOException {
        Path parent = target.getParent();
        Path temporary = Files.createTempFile(parent, ".ccgui-hook-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void pruneBackups(Path backupDirectory) {
        try (var files = Files.list(backupDirectory)) {
            List<Path> backups = files
                    .filter(path -> Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> path.getFileName().toString().endsWith(".bak"))
                    .sorted(java.util.Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .toList();
            for (int index = 20; index < backups.size(); index++) {
                Files.deleteIfExists(backups.get(index));
            }
        } catch (IOException error) {
            LOG.debug("[HookToggle] Backup retention could not complete", error);
        }
    }

    // ── hooks 树操作(含 matcher 包装容器簿记) ──────────────────────────────

    private record HookMatch(String event, String matcher, JsonObject hook, JsonArray parent,
                             int index, int parentIndex, boolean wrapped) {
    }

    private static HookMatch findClaudeHook(JsonObject root, String sourceId, String scope,
                                            Path location, JsonObject request) {
        JsonElement hooksElement = root.get("hooks");
        if (hooksElement == null || !hooksElement.isJsonObject()) {
            return null;
        }
        for (String event : hooksElement.getAsJsonObject().keySet()) {
            JsonElement eventValue = hooksElement.getAsJsonObject().get(event);
            if (!eventValue.isJsonArray()) {
                continue;
            }
            JsonArray eventArray = eventValue.getAsJsonArray();
            for (int i = 0; i < eventArray.size(); i++) {
                JsonElement element = eventArray.get(i);
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject object = element.getAsJsonObject();
                JsonElement nested = object.get("hooks");
                if (nested != null && nested.isJsonArray()) {
                    JsonArray nestedArray = nested.getAsJsonArray();
                    String matcher = stringValue(object, "matcher");
                    for (int j = 0; j < nestedArray.size(); j++) {
                        JsonElement child = nestedArray.get(j);
                        if (child.isJsonObject() && matchesSourceId(sourceId, scope, location, event,
                                child.getAsJsonObject(), request, event + "/" + i + "/hooks/" + j)) {
                            return new HookMatch(event, matcher, child.getAsJsonObject(), nestedArray, j, i, true);
                        }
                    }
                } else if (matchesSourceId(sourceId, scope, location, event, object, request, event + "/" + i)) {
                    return new HookMatch(event, stringValue(object, "matcher"), object, eventArray, i, -1, false);
                }
            }
        }
        return null;
    }

    private static boolean matchesSourceId(String sourceId, String scope, Path location, String event,
                                           JsonObject hook, JsonObject request, String managedKey) {
        if (request.has("managedKey") && request.get("managedKey").isJsonPrimitive()) {
            return managedKey.equals(request.get("managedKey").getAsString());
        }
        String command = stringValue(hook, "command");
        String expected = "claude-" + scope.toLowerCase() + "-" + ClaudeHookCatalogService.shortHash(
                location.toAbsolutePath().normalize() + "|" + event + "|" + (command == null ? "" : command));
        return (expected + "-" + ClaudeHookCatalogService.shortHash(managedKey)).equals(sourceId);
    }

    private static void removeClaudeHook(JsonObject root, HookMatch match) {
        match.parent().remove(match.index());
        if (match.wrapped() && match.parent().isEmpty()) {
            root.getAsJsonObject("hooks").getAsJsonArray(match.event()).remove(match.parentIndex());
        }
    }

    private static boolean containsClaudeHook(JsonObject root, JsonObject entry) {
        JsonElement hooks = root.get("hooks");
        if (hooks == null || !hooks.isJsonObject()) {
            return false;
        }
        JsonElement event = hooks.getAsJsonObject().get(entry.get("event").getAsString());
        if (event == null || !event.isJsonArray()) {
            return false;
        }
        boolean wrapped = entry.has("wrapped") && entry.get("wrapped").getAsBoolean();
        for (JsonElement value : event.getAsJsonArray()) {
            if (!value.isJsonObject()) {
                continue;
            }
            JsonObject candidate = value.getAsJsonObject();
            if (!wrapped && candidate.equals(entry.get("hook"))) {
                return true;
            }
            if (wrapped && Objects.equals(stringValue(entry, "matcher"), stringValue(candidate, "matcher"))
                    && candidate.has("hooks") && candidate.get("hooks").isJsonArray()) {
                for (JsonElement child : candidate.getAsJsonArray("hooks")) {
                    if (child.equals(entry.get("hook"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // 索引把已禁用兄弟一并计入,恢复顺序不会重排 handler
    private static int originalOrderIndex(JsonArray disabled, JsonObject entry) {
        List<Integer> removed = new ArrayList<>();
        for (JsonElement value : disabled) {
            JsonObject sibling = value.getAsJsonObject();
            if (sibling.has("orderIndex") && sameClaudeContainer(entry, sibling)) {
                removed.add(sibling.get("orderIndex").getAsInt());
            }
        }
        removed.sort(Integer::compareTo);
        int index = entry.get("index").getAsInt();
        for (int prior : removed) {
            if (prior <= index) {
                index++;
            }
        }
        return index;
    }

    private static int restoredOrderIndex(JsonArray disabled, JsonObject entry) {
        if (!entry.has("orderIndex")) {
            return entry.get("index").getAsInt();
        }
        int original = entry.get("orderIndex").getAsInt();
        int index = original;
        for (JsonElement value : disabled) {
            JsonObject sibling = value.getAsJsonObject();
            if (sibling.has("orderIndex") && sameClaudeContainer(entry, sibling)
                    && sibling.get("orderIndex").getAsInt() < original) {
                index--;
            }
        }
        return index;
    }

    private static boolean sameClaudeContainer(JsonObject first, JsonObject second) {
        for (String field : new String[] {"location", "event", "wrapped", "parentIndex"}) {
            if (!Objects.equals(first.get(field), second.get(field))) {
                return false;
            }
        }
        return true;
    }

    private static TreeSet<Integer> removedEventIndices(JsonArray disabled, JsonObject entry) {
        TreeSet<Integer> indices = new TreeSet<>();
        for (JsonElement value : disabled) {
            JsonObject sibling = value.getAsJsonObject();
            if (!Objects.equals(entry.get("location"), sibling.get("location"))
                    || !Objects.equals(entry.get("event"), sibling.get("event"))) {
                continue;
            }
            if (!sibling.get("wrapped").getAsBoolean()) {
                indices.add(sibling.get("orderIndex").getAsInt());
            } else if (sibling.has("containerRemoved") && sibling.get("containerRemoved").getAsBoolean()) {
                indices.add(sibling.get("parentIndex").getAsInt());
            }
        }
        return indices;
    }

    private static int originalEventIndex(JsonArray disabled, JsonObject entry, int index) {
        for (int removed : removedEventIndices(disabled, entry)) {
            if (removed <= index) {
                index++;
            }
        }
        return index;
    }

    private static int restoredEventIndex(JsonArray disabled, JsonObject entry, int original) {
        return original - removedEventIndices(disabled, entry).headSet(original).size();
    }

    private static void markContainerPresent(JsonArray disabled, JsonObject entry, boolean present) {
        for (JsonElement value : disabled) {
            JsonObject sibling = value.getAsJsonObject();
            if (sameClaudeContainer(entry, sibling)) {
                sibling.addProperty("containerRemoved", !present);
            }
        }
    }

    private static boolean matchesContainer(JsonObject candidate, JsonObject entry) {
        JsonObject metadata = candidate.deepCopy();
        metadata.remove("hooks");
        return metadata.equals(entry.get("container")) && candidate.has("hooks") && candidate.get("hooks").isJsonArray();
    }

    private static boolean restoreClaudeHook(JsonObject root, JsonObject entry, JsonArray disabled) {
        JsonObject hook = entry.getAsJsonObject("hook").deepCopy();
        String event = entry.get("event").getAsString();
        String matcher = entry.has("matcher") ? entry.get("matcher").getAsString() : null;
        int index = restoredOrderIndex(disabled, entry);
        JsonObject hooks = root.has("hooks") && root.get("hooks").isJsonObject()
                ? root.getAsJsonObject("hooks") : new JsonObject();
        if (!root.has("hooks") || root.get("hooks").isJsonNull()) {
            root.add("hooks", hooks);
        }
        JsonArray eventArray = hooks.has(event) && hooks.get(event).isJsonArray()
                ? hooks.getAsJsonArray(event) : new JsonArray();
        if (!hooks.has(event)) {
            hooks.add(event, eventArray);
        }
        if (entry.has("wrapped") && entry.get("wrapped").getAsBoolean()) {
            int parentIndex = restoredEventIndex(disabled, entry, entry.get("parentIndex").getAsInt());
            boolean removed = entry.has("containerRemoved") && entry.get("containerRemoved").getAsBoolean();
            JsonObject parent = removed ? null : findContainer(eventArray, parentIndex, entry);
            if (parent != null) {
                insert(parent.getAsJsonArray("hooks"), index, hook);
                return true;
            }
            // 组被外部移动 / 删除:按记录重建而非丢弃
            JsonObject wrapper = entry.has("container") && entry.get("container").isJsonObject()
                    ? entry.getAsJsonObject("container").deepCopy() : new JsonObject();
            if (matcher != null) {
                wrapper.addProperty("matcher", matcher);
            }
            JsonArray nested = new JsonArray();
            nested.add(hook);
            wrapper.add("hooks", nested);
            insert(eventArray, parentIndex, wrapper);
            markContainerPresent(disabled, entry, true);
            return true;
        }
        insert(eventArray, restoredEventIndex(disabled, entry, entry.get("orderIndex").getAsInt()), hook);
        return true;
    }

    private static JsonObject findContainer(JsonArray groups, int preferredIndex, JsonObject entry) {
        if (preferredIndex >= 0 && preferredIndex < groups.size() && groups.get(preferredIndex).isJsonObject()
                && matchesContainer(groups.get(preferredIndex).getAsJsonObject(), entry)) {
            return groups.get(preferredIndex).getAsJsonObject();
        }
        for (JsonElement group : groups) {
            if (group.isJsonObject() && matchesContainer(group.getAsJsonObject(), entry)) {
                return group.getAsJsonObject();
            }
        }
        return null;
    }

    private static void insert(JsonArray array, int index, JsonElement value) {
        int insertionPoint = Math.max(0, Math.min(index, array.size()));
        JsonArray copy = new JsonArray();
        for (int i = 0; i < array.size(); i++) {
            if (i == insertionPoint) {
                copy.add(value);
            }
            copy.add(array.get(i));
        }
        if (insertionPoint == array.size()) {
            copy.add(value);
        }
        while (array.size() > 0) {
            array.remove(0);
        }
        for (JsonElement element : copy) {
            array.add(element);
        }
    }

    // ── 校验与请求/响应工具 ──────────────────────────────────────────────────

    private Path validateClaudeTarget(Path project, String location) {
        try {
            if (location == null || CONTROL_CHARACTERS.matcher(location).find()) {
                return null;
            }
            Path target = Paths.get(location).toAbsolutePath().normalize();
            if (!isClaudeSettings(target, project)) {
                return null;
            }
            if (Files.isRegularFile(target) && !Files.isSymbolicLink(target)) {
                return target;
            }
        } catch (RuntimeException ignored) {
            // 非法路径由调用方拒绝
        }
        return null;
    }

    private boolean isClaudeSettings(Path target, Path project) {
        Path normalized = target.toAbsolutePath().normalize();
        if (normalized.equals(claudeDir.resolve("settings.json"))) {
            return true;
        }
        if (project == null) {
            return false;
        }
        Path projectClaude = project.resolve(".claude");
        return normalized.equals(projectClaude.resolve("settings.json"))
                || normalized.equals(projectClaude.resolve("settings.local.json"));
    }

    private static JsonObject findDisabledClaude(JsonArray entries, Path location, String sourceId) {
        for (JsonElement element : entries) {
            JsonObject entry = element.getAsJsonObject();
            if (sourceId.equals(entry.get("sourceId").getAsString())
                    && location.toString().equals(entry.get("location").getAsString())) {
                return entry;
            }
        }
        return null;
    }

    private JsonObject withLock(Path directory, JsonObject request, ToggleOperation operation) {
        try {
            HookLocalStorage.prepare(userHome, HookLocalStorage.directory(userHome, "state", directory));
            Path lockPath = HookLocalStorage.directory(userHome, "state", directory).resolve(".ccgui-hooks-toggle.lock");
            if (Files.isSymbolicLink(lockPath)) {
                return failure(request, "HOOK_TOGGLE_LOCK_FAILED");
            }
            try (HookLocalStorage.SourceLock lock = HookLocalStorage.tryLock(lockPath)) {
                if (lock == null) {
                    return failure(request, "HOOK_TOGGLE_LOCKED");
                }
                return operation.apply();
            }
        } catch (IOException e) {
            return failure(request, "HOOK_TOGGLE_LOCK_FAILED");
        }
    }

    private static String requiredString(JsonObject object, String key) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) {
            throw new IllegalArgumentException(key);
        }
        return object.get(key).getAsString();
    }

    private static String stringValue(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static Path normalizeProject(String projectRoot) {
        if (projectRoot == null || projectRoot.isBlank()) {
            return null;
        }
        try {
            return Paths.get(projectRoot).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject success() {
        JsonObject result = new JsonObject();
        result.addProperty("success", true);
        return result;
    }

    private static JsonObject failure(String code) {
        JsonObject result = new JsonObject();
        result.addProperty("success", false);
        result.addProperty("errorCode", code);
        return result;
    }

    private static JsonObject failure(JsonObject request, String code) {
        JsonObject result = failure(code);
        if (request != null) {
            if (request.has("sourceId") && request.get("sourceId").isJsonPrimitive()) {
                result.addProperty("sourceId", request.get("sourceId").getAsString());
            }
            attachRequestId(result, request);
        }
        return result;
    }

    private static void attachRequestId(JsonObject result, JsonObject request) {
        if (request.has("requestId") && request.get("requestId").isJsonPrimitive()) {
            result.addProperty("requestId", request.get("requestId").getAsString());
        }
    }

    @FunctionalInterface
    private interface ToggleOperation {
        JsonObject apply();
    }
}
