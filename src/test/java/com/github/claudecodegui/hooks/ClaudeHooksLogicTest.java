package com.github.claudecodegui.hooks;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Claude hooks 切片纯逻辑单测(临时目录夹具,无 Platform 依赖):
 * settings 字节保序替换 / catalog 扫描与禁用合并 / 可逆启停全链(含修订守卫、
 * 共享文件确认、matcher 包装容器簿记)。
 */
public class ClaudeHooksLogicTest {

    private static final String SETTINGS_WITH_HOOKS = """
            {
              "model": "sonnet",
              "hooks": {
                "PreToolUse": [
                  {"matcher": "Bash", "hooks": [
                    {"type": "command", "command": "echo guard", "secretToken": "abc123"}
                  ]},
                  {"type": "command", "command": "echo plain"}
                ]
              }
            }
            """;

    // ── HookJsonSource ────────────────────────────────────────────────────────

    @Test
    public void replaceHooksPreservesUnrelatedBytes() throws Exception {
        JsonObject hooks = JsonParser.parseString("{\"PreToolUse\": []}").getAsJsonObject();
        String replaced = HookJsonSource.replaceHooks(SETTINGS_WITH_HOOKS, hooks);
        assertTrue(replaced.contains("\"model\": \"sonnet\""));
        assertFalse(replaced.contains("echo guard"));
        assertTrue(replaced.contains("\"PreToolUse\": []"));
        // 缩进风格保持(2 空格)
        assertTrue(replaced.contains("\n  \"model\""));
    }

    @Test
    public void replaceHooksInsertsMemberWhenMissing() throws Exception {
        String source = "{\n  \"model\": \"sonnet\"\n}";
        JsonObject hooks = JsonParser.parseString("{\"Stop\": [{\"type\": \"command\", \"command\": \"x\"}]}")
                .getAsJsonObject();
        String replaced = HookJsonSource.replaceHooks(source, hooks);
        JsonObject parsed = JsonParser.parseString(replaced).getAsJsonObject();
        assertEquals("sonnet", parsed.get("model").getAsString());
        assertTrue(parsed.getAsJsonObject("hooks").getAsJsonArray("Stop").size() == 1);
    }

    @Test
    public void replaceHooksRejectsNonObjectSource() {
        JsonObject hooks = new JsonObject();
        try {
            HookJsonSource.replaceHooks("[]", hooks);
            throw new AssertionError("expected IOException");
        } catch (IOException expected) {
            // 非对象 settings 拒绝
        }
    }

    // ── catalog ───────────────────────────────────────────────────────────────

    private static Path writeSettings(Path dir, String content) throws IOException {
        Files.createDirectories(dir);
        Path settings = dir.resolve("settings.json");
        Files.writeString(settings, content, StandardCharsets.UTF_8);
        return settings;
    }

    @Test
    public void catalogScansEnabledHooksWithRedactionAndValidation() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        writeSettings(claudeDir, SETTINGS_WITH_HOOKS);
        ClaudeHookCatalogService service = new ClaudeHookCatalogService(home, claudeDir);

        JsonObject catalog = service.scan(null);
        JsonArray items = catalog.getAsJsonArray("items");
        assertEquals(2, items.size());
        JsonObject wrapped = items.get(0).getAsJsonObject();
        assertEquals("PreToolUse", wrapped.get("event").getAsString());
        assertEquals("Bash", wrapped.get("matcher").getAsString());
        // 命令预览正常;扩展字段(未知键)中的 secret 被脱敏
        assertEquals("echo guard", wrapped.get("command").getAsString());
        String extensions = wrapped.getAsJsonObject("extensions").toString();
        assertFalse("secret should be redacted", extensions.contains("abc123"));
        assertTrue(extensions.contains("secretToken"));
        assertEquals("GLOBAL", wrapped.get("scope").getAsString());
        assertTrue(wrapped.get("enabled").getAsBoolean());
        assertEquals("ccgui-managed", wrapped.get("toggleMode").getAsString());

        JsonObject plain = items.get(1).getAsJsonObject();
        assertEquals("echo plain", plain.get("command").getAsString());
        assertNull(plain.get("matcher"));
    }

    @Test
    public void catalogMergesDisabledHooksFromStateStore() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        Path settings = writeSettings(claudeDir, SETTINGS_WITH_HOOKS);
        // 预置禁用状态:停用 plain hook(条目指向同一 settings 文件)
        JsonObject disabledEntry = new JsonObject();
        disabledEntry.addProperty("sourceId", "claude-disabled-1");
        disabledEntry.addProperty("location", settings.toAbsolutePath().normalize().toString());
        disabledEntry.addProperty("event", "PreToolUse");
        disabledEntry.addProperty("wrapped", false);
        disabledEntry.addProperty("index", 1);
        disabledEntry.addProperty("parentIndex", -1);
        disabledEntry.addProperty("orderIndex", 1);
        disabledEntry.add("hook", JsonParser.parseString(
                "{\"type\": \"command\", \"command\": \"echo plain\"}").getAsJsonObject());
        JsonObject state = ClaudeHookToggleStateStore.emptyState();
        state.getAsJsonArray("disabledClaude").add(disabledEntry);
        new ClaudeHookToggleStateStore(home.toAbsolutePath().normalize(), settings.getParent()).write(state);

        JsonObject catalog = new ClaudeHookCatalogService(home, claudeDir).scan(null);
        JsonArray items = catalog.getAsJsonArray("items");
        assertEquals(3, items.size());
        JsonObject disabled = findDisabledItem(items);
        assertFalse(disabled.get("enabled").getAsBoolean());
        assertEquals("CCGUI_MANAGED_TOGGLE", disabled.get("toggleReason").getAsString());
        assertEquals("echo plain", disabled.get("command").getAsString());
    }


    private static JsonObject toggleRequest(Path settings, String scope, JsonObject item,
                                            String expectedRevision, boolean enabled) {
        JsonObject request = new JsonObject();
        request.addProperty("provider", "claude");
        request.addProperty("location", settings.toAbsolutePath().normalize().toString());
        request.addProperty("scope", scope);
        request.addProperty("sourceId", item.get("sourceId").getAsString());
        if (item.has("managedKey")) {
            request.addProperty("managedKey", item.get("managedKey").getAsString());
        }
        request.addProperty("expectedRevision", expectedRevision);
        request.addProperty("enabled", enabled);
        return request;
    }

    // ── toggle ────────────────────────────────────────────────────────────────

    private static JsonObject catalogFirstItem(JsonObject catalog) {
        return catalog.getAsJsonArray("items").get(0).getAsJsonObject();
    }

    private static JsonObject findDisabledItem(JsonArray items) {
        for (var element : items) {
            JsonObject item = element.getAsJsonObject();
            if (!item.get("enabled").getAsBoolean()) {
                return item;
            }
        }
        throw new AssertionError("no disabled item in catalog: " + items);
    }

    private static String revisionOf(JsonObject item) {
        return item.get("revision").getAsString();
    }

    @Test
    public void disableAndEnableRoundTripRestoresOriginalOrder() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        Path settings = writeSettings(claudeDir, SETTINGS_WITH_HOOKS);
        String original = Files.readString(settings, StandardCharsets.UTF_8);
        ClaudeHookCatalogService catalog = new ClaudeHookCatalogService(home, claudeDir);
        ClaudeHookToggleService toggle = new ClaudeHookToggleService(home, claudeDir);
        JsonObject first = catalogFirstItem(catalog.scan(null));

        // 禁用 wrapped matcher 容器内的 hook
        JsonObject disableRequest = toggleRequest(settings, "GLOBAL", first, revisionOf(first), false);
        JsonObject disabled = toggle.toggle(null, disableRequest);
        assertTrue("disable should succeed: " + disabled, disabled.get("success").getAsBoolean());
        String currentRevision = disabled.get("revision").getAsString();

        // settings 不再含被禁 hook;其余字节保留
        String afterDisable = Files.readString(settings, StandardCharsets.UTF_8);
        assertFalse(afterDisable.contains("echo guard"));
        assertTrue(afterDisable.contains("echo plain"));
        assertTrue(afterDisable.contains("\"model\": \"sonnet\""));

        // catalog:禁用项出现(enabled=false;状态库条目合并于扫描前)
        JsonObject recatalog = catalog.scan(null);
        assertEquals(2, recatalog.getAsJsonArray("items").size());
        JsonObject disabledItem = findDisabledItem(recatalog.getAsJsonArray("items"));
        assertFalse(disabledItem.get("enabled").getAsBoolean());

        // 重新启用(带旧 revision → 冲突;守卫生效)。禁用项经 catalog 回读,
        // 以其 state-store sourceId(claude-disabled-*)发起——与前端行为一致
        JsonObject enableRequest = toggleRequest(settings, "GLOBAL", disabledItem, revisionOf(first), true);
        enableRequest.remove("managedKey");
        JsonObject conflicted = toggle.toggle(null, enableRequest);
        assertFalse(conflicted.get("success").getAsBoolean());
        assertEquals("HOOK_REVISION_CONFLICT", conflicted.get("errorCode").getAsString());

        enableRequest.addProperty("expectedRevision", currentRevision);
        JsonObject enabled = toggle.toggle(null, enableRequest);
        assertTrue("enable should succeed: " + enabled, enabled.get("success").getAsBoolean());

        // 原文件字节级恢复(顺序 + 容器结构)
        String afterEnable = Files.readString(settings, StandardCharsets.UTF_8);
        assertTrue(afterEnable.contains("echo guard"));
        assertTrue(afterEnable.contains("\"matcher\": \"Bash\""));
        assertEquals(JsonParser.parseString(original).getAsJsonObject(),
                JsonParser.parseString(afterEnable).getAsJsonObject());
        // 状态库清空
        assertEquals(0, new ClaudeHookToggleStateStore(home.toAbsolutePath().normalize(), settings.getParent())
                .readStrict().getAsJsonArray("disabledClaude").size());
    }

    @Test
    public void sharedProjectSettingsRequiresExplicitConfirmation() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        Path project = Files.createTempDirectory("hooks-project");
        Path settings = writeSettings(project.resolve(".claude"), SETTINGS_WITH_HOOKS);
        ClaudeHookCatalogService catalog = new ClaudeHookCatalogService(home, claudeDir);
        ClaudeHookToggleService toggle = new ClaudeHookToggleService(home, claudeDir);
        JsonObject item = catalogFirstItem(catalog.scan(project.toString()));

        JsonObject request = toggleRequest(settings, "PROJECT", item, revisionOf(item), false);
        JsonObject refused = toggle.toggle(project.toString(), request);
        assertFalse(refused.get("success").getAsBoolean());
        assertEquals("HOOK_SHARED_CONFIRMATION_REQUIRED", refused.get("errorCode").getAsString());

        request.addProperty("confirmSharedChange", true);
        JsonObject allowed = toggle.toggle(project.toString(), request);
        assertTrue(allowed.get("success").getAsBoolean());
    }

    @Test
    public void revisionConflictBlocksStaleWrite() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        Path settings = writeSettings(claudeDir, SETTINGS_WITH_HOOKS);
        ClaudeHookCatalogService catalog = new ClaudeHookCatalogService(home, claudeDir);
        ClaudeHookToggleService toggle = new ClaudeHookToggleService(home, claudeDir);
        JsonObject item = catalogFirstItem(catalog.scan(null));

        // 外部修改文件 → 旧 revision 必须被拒
        Files.writeString(settings, SETTINGS_WITH_HOOKS.replace("sonnet", "opus"), StandardCharsets.UTF_8);
        JsonObject request = toggleRequest(settings, "GLOBAL", item, revisionOf(item), false);
        JsonObject refused = toggle.toggle(null, request);
        assertFalse(refused.get("success").getAsBoolean());
        assertEquals("HOOK_REVISION_CONFLICT", refused.get("errorCode").getAsString());
    }

    @Test
    public void nonClaudeSettingsPathIsRejected() throws Exception {
        Path home = Files.createTempDirectory("hooks-home");
        Path claudeDir = home.resolve(".claude");
        Path elsewhere = writeSettings(home.resolve("other"), "{}");
        ClaudeHookToggleService toggle = new ClaudeHookToggleService(home, claudeDir);
        JsonObject request = new JsonObject();
        request.addProperty("provider", "claude");
        request.addProperty("location", elsewhere.toAbsolutePath().normalize().toString());
        request.addProperty("scope", "GLOBAL");
        request.addProperty("sourceId", "x");
        request.addProperty("expectedRevision", "missing");
        request.addProperty("enabled", false);
        JsonObject refused = toggle.toggle(null, request);
        assertFalse(refused.get("success").getAsBoolean());
        assertEquals("INVALID_HOOK_PATH", refused.get("errorCode").getAsString());
    }
}
