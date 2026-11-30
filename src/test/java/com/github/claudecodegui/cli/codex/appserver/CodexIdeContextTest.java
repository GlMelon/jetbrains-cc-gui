package com.github.claudecodegui.cli.codex.appserver;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * CodexIdeContext / CodexContextSupportProbe 纯函数单测:ide_context 紧凑格式化
 * 与 additionalContext schema 判定(移植上游 codex-ide-context.js 语义)。
 */
public class CodexIdeContextTest {

    // ── CodexIdeContext ───────────────────────────────────────────────────────

    @Test
    public void describesWorkspaceRootAndActiveFileWithLineAnchor() {
        JsonObject opened = JsonParser.parseString("""
                {"active": "src/App.java", "workspaceRoot": "D:/work/demo",
                 "selection": {"selectedText": "int x = 1;", "startLine": 10, "endLine": 12}}
                """).getAsJsonObject();
        String value = CodexIdeContext.describe(opened);
        assertEquals("""
                Workspace root: `D:/work/demo`
                Active file: `src/App.java#L10-12`
                The user has selected code in the active file (1 line); the selection content is included in the user's message.
                """.strip(), value.strip());
        assertTrue(CodexIdeContext.hasEditorState(opened));
    }

    @Test
    public void singleLineSelectionUsesSingleAnchor() {
        JsonObject opened = JsonParser.parseString("""
                {"active": "A.java", "selection": {"selectedText": "x", "startLine": 7, "endLine": 7}}
                """).getAsJsonObject();
        assertTrue(CodexIdeContext.describe(opened).contains("A.java#L7`"));
    }

    @Test
    public void emptyWithoutEditorState() {
        assertFalse(CodexIdeContext.hasEditorState(null));
        assertFalse(CodexIdeContext.hasEditorState(new JsonObject()));
        assertFalse(CodexIdeContext.hasEditorState(JsonParser.parseString("{\"selection\":{}}").getAsJsonObject()));
        assertEquals("", CodexIdeContext.describe(null));
    }

    // ── CodexContextSupportProbe.schemaSupportsAdditionalContext ──────────────

    @Test
    public void schemaWithAdditionalContextPropertyIsSupported() {
        JsonObject schema = JsonParser.parseString("""
                {"type": "object", "properties": {"input": {}, "additionalContext": {"type": "object"}}}
                """).getAsJsonObject();
        assertTrue(CodexContextSupportProbe.schemaSupportsAdditionalContext(schema));
    }

    @Test
    public void schemaWithoutPropertyOrMalformedIsUnsupported() {
        assertFalse(CodexContextSupportProbe.schemaSupportsAdditionalContext(
                JsonParser.parseString("{\"properties\": {\"input\": {}}}").getAsJsonObject()));
        assertFalse(CodexContextSupportProbe.schemaSupportsAdditionalContext(
                JsonParser.parseString("{\"type\": \"object\"}").getAsJsonObject()));
        assertFalse(CodexContextSupportProbe.schemaSupportsAdditionalContext(null));
    }
}
