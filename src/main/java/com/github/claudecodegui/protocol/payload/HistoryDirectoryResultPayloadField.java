package com.github.claudecodegui.protocol.payload;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Turn directory result wire-field SSOT(B2 跨分页提问目录)。
 *
 * <p>索引响应只带 PROMPTS;seek 响应只带 MESSAGES(半 schema-less 透传,前端按
 * ClaudeMessage 严格判型);任何失败(含过期/异常)都必须答 ERROR,不允许静默
 * 丢弃让前端干等超时。前端按 requestId 关联请求,无需回显 turn。
 */
public enum HistoryDirectoryResultPayloadField {
    REQUEST_ID("requestId", "string", false),
    SESSION_ID("sessionId", "string", false),
    PROMPTS("prompts", "Array<{ turn: number; id: string; text: string }>", true),
    MESSAGES("messages", "Array<Record<string, unknown>>", true),
    ERROR("error", "string", true);

    private final String wireKey;
    private final String tsType;
    private final boolean optional;

    HistoryDirectoryResultPayloadField(String wireKey, String tsType, boolean optional) {
        this.wireKey = wireKey;
        this.tsType = tsType;
        this.optional = optional;
    }

    public String wireKey() { return wireKey; }
    public String tsType() { return tsType; }
    public boolean optional() { return optional; }

    public static Set<String> wireKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (HistoryDirectoryResultPayloadField field : values()) {
            keys.add(field.wireKey);
        }
        return keys;
    }
}
