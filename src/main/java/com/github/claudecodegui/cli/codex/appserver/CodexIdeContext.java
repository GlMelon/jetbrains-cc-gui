package com.github.claudecodegui.cli.codex.appserver;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * codex {@code additionalContext.ide_context} 值的纯函数格式化(上游
 * {@code codex-ide-context.js} 的 ide_context 语义,适配本地 openedFiles 载荷形状:
 * {@code {active, selection:{selectedText,startLine,endLine}, isWorkspace, workspaceRoot, ...}})。
 * <p>
 * 有意差异(勿视为遗漏):本地工作区 / 引用文件 / 终端 / 选区<b>正文</b>等格式化上下文
 * 由 SessionContextService.buildCodexContextAppend 统一拼入消息文本(codex 协议族共用,
 * 总则四复用),不经 additionalContext 重复携带;本类只产出紧凑的编辑器状态摘要,
 * 并在原生字段可用时消除 buildPromptText 的原始 openedFiles JSON 重复段。
 * 无 I/O、无状态,直接单测。
 */
final class CodexIdeContext {

    private CodexIdeContext() {
    }

    /** 是否有可产出的编辑器状态(无 active 且非 workspace → 空,调用方省略字段)。 */
    static boolean hasEditorState(@Nullable JsonObject openedFiles) {
        return openedFiles != null && !openedFiles.isJsonNull()
                && (hasText(openedFiles, "active") || hasText(openedFiles, "workspaceRoot"));
    }

    /**
     * 紧凑 ide_context 值:workspace root + active file(含行号锚)+ 选区规模提示。
     * 选区正文不复制(正文已在用户消息中),只声明存在与规模。
     */
    static @NotNull String describe(@Nullable JsonObject openedFiles) {
        if (openedFiles == null || openedFiles.isJsonNull()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (hasText(openedFiles, "workspaceRoot")) {
            sb.append("Workspace root: `").append(openedFiles.get("workspaceRoot").getAsString()).append("`\n");
        }
        String active = hasText(openedFiles, "active") ? openedFiles.get("active").getAsString() : null;
        if (active != null) {
            sb.append("Active file: `").append(active);
            Integer startLine = getInt(openedFiles, "selection", "startLine");
            Integer endLine = getInt(openedFiles, "selection", "endLine");
            if (startLine != null && endLine != null) {
                sb.append(startLine.equals(endLine) ? "#L" + startLine : "#L" + startLine + "-" + endLine);
            }
            sb.append("`\n");
        }
        String selectedText = getSelectionText(openedFiles);
        if (selectedText != null) {
            int lineCount = selectedText.split("\n", -1).length;
            sb.append("The user has selected code in the active file (")
                    .append(lineCount).append(lineCount == 1 ? " line" : " lines")
                    .append("); the selection content is included in the user's message.\n");
        }
        return sb.toString();
    }

    private static @Nullable String getSelectionText(@NotNull JsonObject openedFiles) {
        if (!openedFiles.has("selection") || !openedFiles.get("selection").isJsonObject()) {
            return null;
        }
        JsonObject selection = openedFiles.getAsJsonObject("selection");
        if (!hasText(selection, "selectedText")) {
            return null;
        }
        String text = selection.get("selectedText").getAsString();
        return text.isBlank() ? null : text;
    }

    private static @Nullable Integer getInt(@NotNull JsonObject parent, @NotNull String objectKey,
                                            @NotNull String key) {
        if (!parent.has(objectKey) || !parent.get(objectKey).isJsonObject()) {
            return null;
        }
        JsonObject selection = parent.getAsJsonObject(objectKey);
        if (!selection.has(key) || !selection.get(key).isJsonPrimitive()) {
            return null;
        }
        try {
            return selection.get(key).getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return null;
        }
    }

    private static boolean hasText(@NotNull JsonObject object, @NotNull String key) {
        return object.has(key) && !object.get(key).isJsonNull()
                && object.get(key).isJsonPrimitive()
                && !object.get(key).getAsString().isBlank();
    }
}
