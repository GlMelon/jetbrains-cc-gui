package com.github.claudecodegui.cli.claude;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * steer 结算(cancel_async_message 响应解析)纯函数单测:
 * payload 形状(SDK 对齐)= {subtype, request_id, response:{cancelled}};error/形状
 * 不符 → null(未知态,调用方保守按 delivered 结算)。
 */
public class ClaudeCliSessionParseCancelledTest {

    @Test
    public void parsesWrappedSuccessPayload() {
        assertEquals(Boolean.TRUE, ClaudeCliSession.parseCancelled(
                "{\"subtype\":\"success\",\"request_id\":\"r1\",\"response\":{\"cancelled\":true}}"));
        assertEquals(Boolean.FALSE, ClaudeCliSession.parseCancelled(
                "{\"subtype\":\"success\",\"request_id\":\"r1\",\"response\":{\"cancelled\":false}}"));
    }

    @Test
    public void parsesFlatPayload() {
        assertEquals(Boolean.TRUE, ClaudeCliSession.parseCancelled("{\"cancelled\":true}"));
    }

    @Test
    public void errorOrMalformedPayloadYieldsUnknown() {
        assertNull(ClaudeCliSession.parseCancelled(
                "{\"subtype\":\"error\",\"request_id\":\"r1\",\"error\":\"unknown subtype\"}"));
        assertNull(ClaudeCliSession.parseCancelled("not json at all"));
        assertNull(ClaudeCliSession.parseCancelled(""));
        assertNull(ClaudeCliSession.parseCancelled(null));
        assertNull(ClaudeCliSession.parseCancelled("{\"response\":{\"other\":true}}"));
    }

    @Test
    public void nonTruePrimitiveValuesParseAsFalse() {
        // Gson getAsBoolean semantics: Boolean.parseBoolean for strings, !=0 for
        // numbers — anything not literally true settles false, which errs toward
        // delivered (avoid double-send), the conservative direction.
        assertEquals(Boolean.FALSE, ClaudeCliSession.parseCancelled("{\"cancelled\":\"yes\"}"));
        assertEquals(Boolean.FALSE, ClaudeCliSession.parseCancelled("{\"cancelled\":0}"));
    }
}
