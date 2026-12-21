package com.github.claudecodegui.handler.history;

/** Typed payload for the single-turn seek request (B2 跨分页提问导航). */
public record HistoryTurnRequest(String requestId, String sessionId, Integer turn) {
}
