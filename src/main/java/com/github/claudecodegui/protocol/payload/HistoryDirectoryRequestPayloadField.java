package com.github.claudecodegui.protocol.payload;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Turn directory request wire-field SSOT(B2 跨分页提问目录)。
 *
 * <p>同一组字段服务两个上行 action:{@code load_turn_directory}(索引,TURN 缺省)
 * 与 {@code load_history_turn}(seek 单轮,带 TURN)。provider 不上送——后端按
 * 当前会话 provider 路由(与 {@code load_codex_history_page} 同约定)。
 */
public enum HistoryDirectoryRequestPayloadField {
    REQUEST_ID("requestId", "string", false),
    SESSION_ID("sessionId", "string", false),
    TURN("turn", "number", true);

    private final String wireKey;
    private final String tsType;
    private final boolean optional;

    HistoryDirectoryRequestPayloadField(String wireKey, String tsType, boolean optional) {
        this.wireKey = wireKey;
        this.tsType = tsType;
        this.optional = optional;
    }

    public String wireKey() { return wireKey; }
    public String tsType() { return tsType; }
    public boolean optional() { return optional; }

    public static Set<String> wireKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (HistoryDirectoryRequestPayloadField field : values()) {
            keys.add(field.wireKey);
        }
        return keys;
    }
}
