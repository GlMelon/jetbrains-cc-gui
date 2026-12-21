package com.github.claudecodegui.protocol.payload;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Side-question request wire-field SSOT(/btw 侧问)。
 *
 * <p>服务 {@code ask_side_question} 上行。provider/model 不上送——后端按当前会话
 * provider 路由并取当前 model(与 {@code steer_queued_message} 同约定)。
 */
public enum SideQuestionRequestPayloadField {
    REQUEST_ID("requestId", "string", false),
    QUESTION("question", "string", false);

    private final String wireKey;
    private final String tsType;
    private final boolean optional;

    SideQuestionRequestPayloadField(String wireKey, String tsType, boolean optional) {
        this.wireKey = wireKey;
        this.tsType = tsType;
        this.optional = optional;
    }

    public String wireKey() { return wireKey; }
    public String tsType() { return tsType; }
    public boolean optional() { return optional; }

    public static Set<String> wireKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (SideQuestionRequestPayloadField field : values()) {
            keys.add(field.wireKey);
        }
        return keys;
    }
}
