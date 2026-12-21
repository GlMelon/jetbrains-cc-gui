package com.github.claudecodegui.handler.history;

/** Typed payload for the turn directory index request (B2 跨分页提问目录). */
public record TurnDirectoryRequest(String requestId, String sessionId) {
}
