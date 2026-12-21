package com.github.claudecodegui.protocol.payload;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Side-question result wire-field SSOT(/btw 侧问回执)。
 *
 * <p>服务 {@code side_question.result} 下行(requestId 匹配)。所有失败路径必答
 * error(与 {@code history.directory.result} 同承诺),ANSWER/ERROR 互斥按 STATUS 取舍。
 */
public enum SideQuestionResultPayloadField {
    REQUEST_ID("requestId", "string", false),
    STATUS("status", "'ok' | 'error'", false),
    ANSWER("answer", "string", true),
    ERROR("error", "string", true);

    private final String wireKey;
    private final String tsType;
    private final boolean optional;

    SideQuestionResultPayloadField(String wireKey, String tsType, boolean optional) {
        this.wireKey = wireKey;
        this.tsType = tsType;
        this.optional = optional;
    }

    public String wireKey() { return wireKey; }
    public String tsType() { return tsType; }
    public boolean optional() { return optional; }

    public static Set<String> wireKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (SideQuestionResultPayloadField field : values()) {
            keys.add(field.wireKey);
        }
        return keys;
    }
}
