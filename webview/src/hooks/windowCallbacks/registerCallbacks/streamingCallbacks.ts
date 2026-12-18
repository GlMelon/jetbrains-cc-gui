/**
 * streamingCallbacks.ts
 *
 * Registers window bridge callbacks for streaming:
 * onStreamStart, onContentDelta, onThinkingDelta, onStreamEnd, onBlockReset,
 * onStreamingHeartbeat, onPermissionDenied, plus __flushDeferredStreamingRenders
 * (called after a pending structural snapshot is applied to resume delta rendering).
 */

import { sendAction, subscribePassthroughEvent } from '../../../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../../../generated/protocol';
import { startTransition } from 'react';
import type { UseWindowCallbacksOptions } from '../../useWindowCallbacks';
import type { AssistantResponseStatusPayload, ClaudeMessage, ClaudeRawMessage } from '../../../types';
import { THROTTLE_INTERVAL } from '../../useStreamingMessages';
import { parseSequence } from '../parseSequence';
import { getStreamEndHandlingMode } from '../messageSync';
import { clearStreamScopeState, consumeScopedPendingUpdate, getActiveStreamScopeKey, getOrCreateStreamScopeState, getStreamScopeKey, getScopeLastActivityAt, markScopeActivity, setActiveStreamScopeKey } from '../streamScopeState';
import { registerLegacyAlias } from '../../../bridge';
import { HISTORY_PAGE_SIZE } from '../../../utils/pagination';

/**
 * Scans assistant messages containing tool_use blocks and returns IDs that have
 * no matching tool_result anywhere in the conversation.
 *
 * scope: 'lastTurn'  — only inspect the most recent assistant tool_use group and
 *                       its immediate user follow-up (default; used by
 *                       onPermissionDenied + onStreamEnd, where only the active
 *                       turn can have stragglers).
 * scope: 'all'       — collect every tool_use ID across the whole message list
 *                       and check against every tool_result block anywhere.
 *                       Required by historyLoadComplete because a replayed
 *                       Codex session may contain multiple aborted turns whose
 *                       missing results would otherwise be invisible to the
 *                       lastTurn heuristic.
 *
 * Without this, tool blocks like BashToolGroupBlock keep rendering pending
 * spinners forever because parseBashItem treats `result == null` as "still
 * running".
 */
export function collectUnresolvedToolUseIds(
  messages: ClaudeMessage[],
  scope: 'lastTurn' | 'all' = 'lastTurn',
): string[] {
  const idsToAdd: string[] = [];
  try {
    if (scope === 'all') {
      // Pass 1: gather every tool_result id present anywhere in the conversation.
      const resolvedIds = new Set<string>();
      for (const msg of messages) {
        if (!msg.raw) continue;
        const rawObj = typeof msg.raw === 'string' ? JSON.parse(msg.raw) : msg.raw;
        const content = rawObj?.content ?? rawObj?.message?.content;
        if (!Array.isArray(content)) continue;
        for (const block of content as Array<{ type?: string; tool_use_id?: string }>) {
          if (block?.type === 'tool_result' && block.tool_use_id) {
            resolvedIds.add(block.tool_use_id);
          }
        }
      }
      // Pass 2: flag every assistant tool_use without a matching result.
      for (const msg of messages) {
        if (msg.type !== 'assistant' || !msg.raw) continue;
        const rawObj = typeof msg.raw === 'string' ? JSON.parse(msg.raw) : msg.raw;
        const content = rawObj?.content ?? rawObj?.message?.content;
        if (!Array.isArray(content)) continue;
        for (const block of content as Array<{ type?: string; id?: string }>) {
          if (block?.type === 'tool_use' && block.id
              && !resolvedIds.has(block.id)
              && !window.__deniedToolIds?.has(block.id)) {
            idsToAdd.push(block.id);
          }
        }
      }
      return idsToAdd;
    }

    // scope === 'lastTurn'
    for (let i = messages.length - 1; i >= 0; i--) {
      const msg = messages[i];
      if (msg.type !== 'assistant' || !msg.raw) continue;
      const rawObj = typeof msg.raw === 'string' ? JSON.parse(msg.raw) : msg.raw;
      const content = rawObj.content || rawObj.message?.content;
      if (!Array.isArray(content)) continue;

      const toolUses = content.filter(
        (block: { type?: string; id?: string }) =>
          block.type === 'tool_use' && block.id,
      ) as Array<{ type: string; id: string; name?: string }>;
      if (toolUses.length === 0) continue;

      const nextMsg = messages[i + 1];
      const existingResultIds = new Set<string>();
      if (nextMsg?.type === 'user' && nextMsg.raw) {
        const nextRaw =
          typeof nextMsg.raw === 'string' ? JSON.parse(nextMsg.raw) : nextMsg.raw;
        const nextContent = nextRaw.content || nextRaw.message?.content;
        if (Array.isArray(nextContent)) {
          nextContent.forEach((block: { type?: string; tool_use_id?: string }) => {
            if (block.type === 'tool_result' && block.tool_use_id) {
              existingResultIds.add(block.tool_use_id);
            }
          });
        }
      }

      for (const tu of toolUses) {
        if (!existingResultIds.has(tu.id) && !window.__deniedToolIds?.has(tu.id)) {
          idsToAdd.push(tu.id);
        }
      }
      break;
    }
  } catch (e) {
    console.error('[Frontend] Error in collectUnresolvedToolUseIds:', e);
  }
  return idsToAdd;
}

/**
 * Mark any unresolved tool_use blocks as denied by adding their IDs to
 * window.__deniedToolIds. Called from onStreamEnd's early-return path
 * (handlingMode === 'skip') when no active stream exists but dangling
 * tool_use blocks may still need denial — e.g., after an errored/aborted
 * turn where tool_result never arrives.
 *
 * Idempotent: adding the same ID twice is a no-op on the Set.
 */
function finalizeUnresolvedToolUses(): void {
  try {
    // Access messages from the window-level message store if available.
    // This is a best-effort scan; if messages aren't accessible, skip.
    const messages = (window as any).__latestMessages;
    if (!Array.isArray(messages) || messages.length === 0) {
      return;
    }
    const ids = collectUnresolvedToolUseIds(messages, 'lastTurn');
    if (ids.length === 0) {
      return;
    }
    if (!window.__deniedToolIds) {
      window.__deniedToolIds = new Set<string>();
    }
    for (const id of ids) {
      window.__deniedToolIds.add(id);
    }
  } catch (e) {
    console.error('[Frontend] Error in finalizeUnresolvedToolUses:', e);
  }
}

/**
 * Timeout (ms) for detecting a stalled stream.  If no content/thinking delta
 * arrives for this duration while isStreamingRef is still true, the frontend
 * auto-recovers by forcing the stream-end cleanup.  This guards against the
 * backend onStreamEnd signal being silently dropped by JCEF.
 *
 * Set to 180s (3 minutes) to avoid false positives during long tool execution
 * phases (e.g., command execution, file operations, extended model thinking)
 * where no content deltas arrive but the backend is still actively processing.
 * The backend heartbeat mechanism in StreamMessageCoalescer keeps
 * __lastStreamActivityAt bumped via periodic onStreamingHeartbeat calls.
 *
 * Previous value of 60s was too aggressive — the EDT can stall for tens of
 * seconds during large JCEF payload processing or IntelliJ indexing, causing
 * heartbeat JS calls to be queued and the watchdog to fire before they execute.
 */
const STREAM_STALL_TIMEOUT_MS = 180_000;
const STREAM_STALL_CHECK_INTERVAL_MS = 10_000;

/**
 * Whether a streaming assistant bubble has any renderable content yet.
 * An empty bubble (no text, no raw blocks) is an unfilled placeholder that can
 * be safely reused for a new turn instead of being left behind as a ghost.
 */
function streamingBubbleHasContent(message: ClaudeMessage): boolean {
  if (typeof message.content === 'string' && message.content.trim().length > 0) {
    return true;
  }
  const raw = message.raw;
  if (raw && typeof raw === 'object') {
    const content = (raw as { message?: { content?: unknown }; content?: unknown }).message?.content
      ?? (raw as { content?: unknown }).content;
    if (Array.isArray(content) && content.length > 0) return true;
  }
  return false;
}

// Helper to measure total text length from raw blocks (for comparing completeness).
// Handles both object and JSON string formats of raw.
type TextBlock = { type: 'text'; text: string };
const hasTextBlocks = (value: unknown): value is { message: { content: TextBlock[] } } => {
  if (!value || typeof value !== 'object') return false;
  const msg = (value as { message?: unknown }).message;
  if (!msg || typeof msg !== 'object') return false;
  const content = (msg as { content?: unknown }).content;
  return Array.isArray(content);
};
const getTextLenFromRaw = (raw: unknown): number => {
  let parsedRaw: unknown = raw;
  if (typeof raw === 'string') {
    try {
      parsedRaw = JSON.parse(raw);
    } catch (error) {
      console.warn('[Frontend] Failed to parse raw JSON for length comparison:', error);
      return 0;
    }
  }
  if (!hasTextBlocks(parsedRaw)) return 0;
  return parsedRaw.message.content
    .filter((b): b is TextBlock => b?.type === 'text' && typeof b.text === 'string')
    .reduce((sum, b) => sum + b.text.length, 0);
};

const parseAssistantResponseStatusPayload = (raw: unknown): AssistantResponseStatusPayload | null => {
  let parsed: unknown = raw;
  if (typeof raw === 'string') {
    try {
      parsed = JSON.parse(raw);
    } catch (error) {
      console.warn('[Frontend] Failed to parse assistant response phase payload:', error);
      return null;
    }
  }
  if (!parsed || typeof parsed !== 'object') return null;

  const value = parsed as Record<string, unknown>;
  if (
    typeof value.phase !== 'string' ||
    typeof value.providerLabel !== 'string' ||
    typeof value.title !== 'string' ||
    typeof value.active !== 'boolean'
  ) {
    return null;
  }

  return {
    phase: value.phase,
    providerLabel: value.providerLabel,
    title: value.title,
    description: typeof value.description === 'string' ? value.description : undefined,
    elapsedMs: typeof value.elapsedMs === 'number' ? value.elapsedMs : undefined,
    active: value.active,
  };
};

export function registerStreamingCallbacks(options: UseWindowCallbacksOptions): void {
  const {
    setMessages,
    setStreamingActive,
    setLoading,
    setLoadingStartTime,
    setIsThinking,
    setExpandedThinking,
    streamingContentRef,
    streamingThinkingRef,
    isStreamingRef,
    useBackendStreamingRenderRef,
    autoExpandedThinkingKeysRef,
    streamingMessageIndexRef,
    streamingTurnIdRef,
    turnIdCounterRef,
    lastContentUpdateRef,
    contentUpdateTimeoutRef,
    lastThinkingUpdateRef,
    thinkingUpdateTimeoutRef,
    getOrCreateStreamingAssistantIndex,
    patchAssistantForStreaming,
    addToast,
    t,
  } = options;

  // ── Stream stall watchdog ──
  // Tracks the last time we received any streaming activity (delta or
  // updateMessages during streaming).  A periodic check auto-recovers
  // if the backend's onStreamEnd signal was silently lost.
  // Exposed on window so messageCallbacks can also bump this on updateMessages.
  //
  // The interval handle is stored on `window` so that if registerStreamingCallbacks
  // is called again (e.g., HMR, parent re-render), the previous interval is
  // cleared first — preventing multiple watchdogs from running simultaneously.
  if (window.__stallWatchdogInterval != null) {
    clearInterval(window.__stallWatchdogInterval);
    window.__stallWatchdogInterval = null;
  }
  window.__lastStreamActivityAt = 0;

  const clearStallWatchdog = () => {
    if (window.__stallWatchdogInterval != null) {
      clearInterval(window.__stallWatchdogInterval);
      window.__stallWatchdogInterval = null;
    }
  };

  const startStallWatchdog = () => {
    clearStallWatchdog();
    window.__lastStreamActivityAt = Date.now();
    window.__stallWatchdogInterval = setInterval(() => {
      const activeScopeKey = getActiveStreamScopeKey();
      if (!isStreamingRef.current || !activeScopeKey) {
        clearStallWatchdog();
        return;
      }
      const elapsedScope = Date.now() - getScopeLastActivityAt(activeScopeKey);
      const elapsedGlobal = window.__lastStreamActivityAt
        ? Date.now() - window.__lastStreamActivityAt
        : Infinity;
      const elapsed = Math.max(elapsedScope, elapsedGlobal);
      if (elapsed >= STREAM_STALL_TIMEOUT_MS) {
        console.warn(
          `[StreamWatchdog] Stream stalled for ${elapsed}ms (scope=${elapsedScope}ms, global=${elapsedGlobal}ms) — forcing stream-end recovery`,
        );
        clearStallWatchdog();
        // Tag this as a watchdog-triggered recovery so onStreamEnd can log the source
        window.__lastStreamEndSource = 'watchdog';
        // Trigger the same cleanup as onStreamEnd
        if (typeof window.onStreamEnd === 'function') {
          window.onStreamEnd();
        }
      }
    }, STREAM_STALL_CHECK_INTERVAL_MS);
  };

  // [归一化] onStreamStart → stream.start(passthrough 直通)
  registerLegacyAlias('onStreamStart', DOWNSTREAM.STREAM_START);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_START, (raw) => {
    const mode = raw as string | boolean | undefined;
    if (window.__sessionTransitioning) return;
    const isReplayStart = mode === 'replay' || mode === true;
    // Clear any stale pending updateMessages from previous turn.
    // This prevents onStreamEnd from using outdated snapshot data.
    if (typeof window.__cancelPendingUpdateMessages === 'function') {
      window.__cancelPendingUpdateMessages();
    }
    // Explicit null in case the timer already executed (clearing
    // __pendingUpdateTimer) but __pendingUpdateJson was not yet cleared by its
    // callback.
    window.__pendingUpdateJson = null;
    // Clear the previous stream-ended marker when a new turn starts
    window.__lastStreamEndedTurnId = undefined;
    window.__lastStreamEndedAt = undefined;
    window.__activeStreamingResponseId = `response-${Date.now()}-${turnIdCounterRef.current + 1}`;
    // Clear idempotency guard for the new turn
    window.__streamEndProcessedTurnId = undefined;
    window.__streamingDeltaRenderTimer = undefined;
    // Record turn start time for duration calculation in onStreamEnd
    window.__turnStartedAt = Date.now();
    window.__streamingDeltaRenderDeferred = false;
    streamingContentRef.current = '';
    streamingThinkingRef.current = '';
    isStreamingRef.current = true;
    startStallWatchdog();
    useBackendStreamingRenderRef.current = false;
    autoExpandedThinkingKeysRef.current.clear();
    setStreamingActive(true);

    // FIX: Always reset streamingMessageIndexRef regardless of backend streaming mode
    streamingMessageIndexRef.current = -1;
    turnIdCounterRef.current += 1;
    streamingTurnIdRef.current = turnIdCounterRef.current;
    const scopeKey = getStreamScopeKey(
      options.currentProviderRef.current,
      options.currentSessionIdRef.current,
      streamingTurnIdRef.current,
    );
    setActiveStreamScopeKey(scopeKey);
    const scopeState = getOrCreateStreamScopeState(scopeKey);
    scopeState.content = '';
    scopeState.thinking = '';
    scopeState.messageIndex = -1;
    scopeState.isStreaming = true;
    scopeState.backendRendering = false;
    scopeState.pendingUpdateJson = null;
    scopeState.pendingUpdateSequence = null;
    scopeState.pendingUpdateTimer = null;
    scopeState.lastActivityAt = Date.now();
    scopeState.minAcceptedSequence = 0;
    setMessages((prev) => {
      const last = prev[prev.length - 1];
      const shouldReuseExistingPlaceholder =
        last?.type === 'assistant' &&
        last.isStreaming === true &&
        !last.content &&
        !last.raw;
      if ((isReplayStart && last?.type === 'assistant') || shouldReuseExistingPlaceholder) {
        streamingMessageIndexRef.current = prev.length - 1;
        scopeState.messageIndex = streamingMessageIndexRef.current;
        const updated = [...prev];
        updated[prev.length - 1] = {
          ...updated[prev.length - 1],
          isStreaming: true,
          __turnId: streamingTurnIdRef.current,
          __responseId: window.__activeStreamingResponseId ?? undefined,
        };
        return updated;
      }
      // If the last streaming assistant belongs to an OLDER turn, its onStreamEnd
      // was likely dropped (e.g., JCEF async chain breakage). Handle it so new
      // deltas land on a fresh bubble rather than appending to the previous
      // turn's message. This must stay BELOW the replay branch: a replay start
      // reuses the last assistant bubble, and finalizing it here instead would
      // strand the replayed turn's earlier content in a duplicate bubble.
      if (last?.type === 'assistant' && last?.isStreaming) {
        const lastTurnId = (last as { __turnId?: number }).__turnId;
        const currentTurnId = streamingTurnIdRef.current;
        if (typeof lastTurnId === 'number' && lastTurnId > 0 && lastTurnId < currentTurnId) {
          // An EMPTY older streaming bubble is an unfilled placeholder — a
          // duplicate/redundant STREAM_START, or a start that produced no deltas
          // before the next one. Reuse it for this turn instead of finalizing it
          // and appending a second bubble, which would leave a blank ghost behind
          // (and, once the real content lands, read as a duplicated response).
          if (!streamingBubbleHasContent(last)) {
            const reused = [...prev];
            reused[prev.length - 1] = {
              ...last,
              content: '',
              isStreaming: true,
              timestamp: new Date().toISOString(),
              __turnId: currentTurnId,
            };
            streamingMessageIndexRef.current = prev.length - 1;
            return reused;
          }
          // A non-empty older bubble carries real content from a turn whose
          // stream-end was lost — finalize it and open a fresh bubble.
          const finalized = [...prev];
          finalized[prev.length - 1] = { ...last, isStreaming: false };
          streamingMessageIndexRef.current = finalized.length;
          return [
            ...finalized,
            {
              type: 'assistant',
              content: '',
              isStreaming: true,
              timestamp: new Date().toISOString(),
              __turnId: currentTurnId,
            },
          ];
        }
      }
      streamingMessageIndexRef.current = prev.length;
      scopeState.messageIndex = streamingMessageIndexRef.current;
      return [
        ...prev,
        {
          type: 'assistant',
          content: '',
          isStreaming: true,
          timestamp: new Date().toISOString(),
          __turnId: streamingTurnIdRef.current,
          __responseId: window.__activeStreamingResponseId ?? undefined,
        },
      ];
    });
  });

  subscribePassthroughEvent(DOWNSTREAM.STREAM_RESPONSE_PHASE, (raw) => {
    if (window.__sessionTransitioning) return;
    const payload = parseAssistantResponseStatusPayload(raw);
    if (!payload) return;

    if (payload.active) {
      setLoading(true);
      setStreamingActive(true);
    }

    setMessages((prev) => {
      const newMessages = [...prev];
      let idx = streamingMessageIndexRef.current;

      if (!(idx >= 0 && newMessages[idx]?.type === 'assistant' && newMessages[idx].isStreaming === true)) {
        // isStreamingRef.current is the authoritative source — the React state
        // (msg.isStreaming) may be stale because the previous turn's onStreamEnd
        // setMessages(updater) that sets isStreaming:false hasn't been processed
        // yet by React batching.  When the ref says streaming is inactive, don't
        // search — the fallback would find the wrong message and attach the
        // CONNECTING status to a message that already has content, causing the
        // "Connecting / Starting the selected AI runtime" indicator to never show.
        if (isStreamingRef.current) {
          for (let i = newMessages.length - 1; i >= 0; i -= 1) {
            const msg = newMessages[i];
            if (msg?.type === 'assistant' && msg.isStreaming === true) {
              idx = i;
              break;
            }
          }
        }
      }

      if (!(idx >= 0 && newMessages[idx]?.type === 'assistant' && newMessages[idx].isStreaming === true)) {
        if (!payload.active) return prev;
        idx = newMessages.length;
        streamingMessageIndexRef.current = idx;
        newMessages.push({
          type: 'assistant',
          content: '',
          isStreaming: true,
          timestamp: new Date().toISOString(),
          __assistantResponseStatus: payload,
        });
        return newMessages;
      }

      newMessages[idx] = {
        ...newMessages[idx],
        isStreaming: payload.active ? true : newMessages[idx].isStreaming,
        __assistantResponseStatus: payload,
      };
      return newMessages;
    });
  });

  // Timer-scheduled streaming update: a 16ms tick gated by THROTTLE_INTERVAL
  // throttling, mirroring the timer-based scheduling of the updateMessages
  // batching path. setTimeout is used instead of requestAnimationFrame because
  // rAF is paint-cycle gated: in a deprioritized JCEF paint state Chromium
  // defers rAF callbacks indefinitely, so deltas would pile up unrendered
  // until a structural snapshot forces a paint (same root cause the
  // updateMessages batching fixed).
  // Factory that creates a throttled scheduler bound to a specific timeoutRef +
  // lastUpdateRef pair.  patchAssistantForStreaming reads streamingContentRef /
  // streamingThinkingRef from the hook closure, so the factory only needs to
  // know which ref pair to guard against double-scheduling.
  const createStreamingRenderScheduler = (
    timeoutRef: React.MutableRefObject<number | null>,
    lastUpdateRef: React.MutableRefObject<number>,
    markDeltaTimer: boolean,
  ) => {
    const scheduleRender = (): void => {
      if (timeoutRef.current != null) return;
      const timerId = setTimeout(() => {
        timeoutRef.current = null;
        const now = Date.now();
        const elapsed = now - lastUpdateRef.current;
        if (elapsed < THROTTLE_INTERVAL) {
          scheduleRender(); // too soon — retry after another tick
          return;
        }
        lastUpdateRef.current = now;
        if (markDeltaTimer) {
          window.__streamingDeltaRenderTimer = timerId;
        }
        startTransition(() => {
          setMessages((prev) => {
            const newMessages = [...prev];
            let idx: number;
            if (useBackendStreamingRenderRef.current) {
              idx = streamingMessageIndexRef.current;
              if (idx < 0) return prev;
            } else {
              idx = getOrCreateStreamingAssistantIndex(newMessages);
            }
            if (idx >= 0 && newMessages[idx]?.type === 'assistant') {
              newMessages[idx] = patchAssistantForStreaming({
                ...newMessages[idx],
                isStreaming: true,
              });
            }
            return newMessages;
          });
        });
      }, 16) as unknown as number;
      timeoutRef.current = timerId;
    };
    return scheduleRender;
  };

  const scheduleContentRender = createStreamingRenderScheduler(
    contentUpdateTimeoutRef,
    lastContentUpdateRef,
    true,
  );
  const scheduleThinkingRender = createStreamingRenderScheduler(
    thinkingUpdateTimeoutRef,
    lastThinkingUpdateRef,
    false,
  );

  // Resume deferred delta rendering after a pending structural snapshot has
  // been applied. Deltas that arrived while the snapshot was pending are
  // already accumulated in streamingContentRef/streamingThinkingRef; this
  // just re-schedules the timer to flush them.
  window.__flushDeferredStreamingRenders = () => {
    if (!window.__streamingDeltaRenderDeferred || !isStreamingRef.current) return;
    window.__streamingDeltaRenderDeferred = false;
    scheduleContentRender();
    scheduleThinkingRender();
  };

  const getActiveScopeState = () => {
    const scopeKey = getActiveStreamScopeKey();
    return scopeKey ? getOrCreateStreamScopeState(scopeKey) : null;
  };

  // [归一化] onContentDelta → stream.content_delta(passthrough 直通,最高频)
  registerLegacyAlias('onContentDelta', DOWNSTREAM.STREAM_CONTENT_DELTA);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_CONTENT_DELTA, (raw) => {
    const delta = raw as string;
    if (window.__sessionTransitioning) return;
    if (!isStreamingRef.current) return;
    window.__lastStreamActivityAt = Date.now();
    streamingContentRef.current += delta;
    // 注:scopeState.content 不再累加完整文本副本——它此前只写不读(渲染来源是
    // streamingContentRef),保留它在流式期间会与 ref 各持一份完整文本,单 turn 超大输出
    // (工具返回 10MB 文本)时把瞬时内存放大近一倍。这里只追踪活跃度(供 stall 判定/逐出)。
    const scopeState = getActiveScopeState();
    if (scopeState) {
      scopeState.lastActivityAt = Date.now();
      markScopeActivity(getActiveStreamScopeKey());
    }
    if (window.__pendingUpdateTimer != null || window.__pendingUpdateJson != null) {
      // Let the pending structural snapshot establish the message identity first.
      // The snapshot merge already consumes this buffer, so a second React update
      // here would only race the authoritative structural update.
      window.__streamingDeltaRenderDeferred = true;
      return;
    }
    scheduleContentRender();
  });

  // [归一化] onThinkingDelta → stream.thinking_delta(passthrough 直通,最高频)
  registerLegacyAlias('onThinkingDelta', DOWNSTREAM.STREAM_THINKING_DELTA);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_THINKING_DELTA, (raw) => {
    const delta = raw as string;
    if (window.__sessionTransitioning) return;
    if (!isStreamingRef.current) return;
    window.__lastStreamActivityAt = Date.now();
    streamingThinkingRef.current += delta;
    // 同上:scopeState.thinking 不再累加副本,只追踪活跃度。
    const scopeState = getActiveScopeState();
    if (scopeState) {
      scopeState.lastActivityAt = Date.now();
      markScopeActivity(getActiveStreamScopeKey());
    }
    if (window.__pendingUpdateTimer != null || window.__pendingUpdateJson != null) {
      // Same deferral as content deltas: wait for the pending structural
      // snapshot to establish message identity before re-rendering.
      window.__streamingDeltaRenderDeferred = true;
      return;
    }
    scheduleThinkingRender();
  });

  // [归一化] onStreamEnd → stream.end(passthrough 直通)
  registerLegacyAlias('onStreamEnd', DOWNSTREAM.STREAM_END);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_END, (raw) => {
    const sequence = raw as string | number | undefined;
    if (window.__sessionTransitioning) return;

    // Diagnostic: log the source of onStreamEnd for debugging premature stream-end issues
    const source = window.__lastStreamEndSource || 'backend';
    window.__lastStreamEndSource = undefined;
    if (source === 'watchdog') {
      console.warn('[onStreamEnd] Triggered by stall watchdog recovery — possible premature stream-end');
      addToast(t('chat.streamStalledRetrying'), 'warning');
    } else {
      console.log(`[onStreamEnd] Triggered by ${source} (sequence=${sequence})`);
    }

    // Idempotency guard: dual-path delivery (primary via flush callback +
    // fallback via Alarm) may send onStreamEnd twice for the same turn.
    // Only the first arrival takes effect; the second is a no-op.
    //
    // After the first onStreamEnd processes, streamingTurnIdRef is cleared to -1
    // and isStreamingRef is set to false. The second arrival sees these cleared
    // refs and should bail out. We check both conditions:
    // 1. If the current turn ID was already processed (before refs were cleared)
    // 2. If streaming is already inactive (refs were already cleared by first call)
    const currentTurnId = streamingTurnIdRef.current;
    const handlingMode = getStreamEndHandlingMode(
      options.currentProviderRef.current,
      isStreamingRef.current,
      currentTurnId,
    );
    if (currentTurnId > 0 && window.__streamEndProcessedTurnId === currentTurnId) {
      return;
    }
    if (handlingMode === 'skip') {
      // No active stream to finalize (refs already cleared by a prior
      // onStreamEnd, OR the turn never streamed — a non-streaming turn or one
      // that failed before [STREAM_START]). Either way, still mark any dangling
      // tool_use as denied: on an errored/aborted turn the tool_result never
      // arrives, and without this the last tool card spins forever. Idempotent
      // (a no-op when everything is already resolved or already denied).
      finalizeUnresolvedToolUses();
      return;
    }

    clearStallWatchdog();
    const scopeKey = getActiveStreamScopeKey();
    const scopeState = scopeKey ? getOrCreateStreamScopeState(scopeKey) : null;
    const parsedSequence = parseSequence(sequence);
    // Only update minAcceptedUpdateSequence for valid positive sequences.
    // The fallback path sends sequence=-1 which means "no sequence info" —
    // it should not participate in sequence tracking.
    if (parsedSequence != null && parsedSequence >= 0) {
      if (scopeState) {
        scopeState.minAcceptedSequence = Math.max(scopeState.minAcceptedSequence, parsedSequence);
      }
      window.__minAcceptedUpdateSequence = Math.max(window.__minAcceptedUpdateSequence ?? 0, parsedSequence);
    }
    // Notify backend about stream completion for tab status indicator
    sendAction(UPSTREAM.TAB_STATUS_CHANGED, JSON.stringify({ status: 'completed' }));

    // §问题2b 修复:turn 结束后刷新历史列表,新会话立即可见(跨 provider 统一缺陷)。
    // 历史列表纯 pull 驱动,此前只在切 tab/手动按钮/conversion 时拉取,用户新建会话后不刷新
    // (OpenCode 用户倾向留在 chat 视图更易暴露,需重启插件才出现)。分页首页请求走缓存
    // (Claude/Codex)/直读 SQLite(OpenCode),开销小;幂等守卫保证只 pull 一次/turn。
    sendAction(
      UPSTREAM.LOAD_HISTORY_PAGE,
      JSON.stringify({ provider: options.currentProviderRef.current, offset: 0, pageSize: HISTORY_PAGE_SIZE }),
    );

    if (handlingMode === 'minimal') {
      if (typeof window.__cancelPendingUpdateMessages === 'function') {
        window.__cancelPendingUpdateMessages();
      }
      if (scopeKey) {
        clearStreamScopeState(scopeKey);
        setActiveStreamScopeKey(null);
      }
      setStreamingActive(false);
      setLoading(false);
      setLoadingStartTime(null);
      setIsThinking(false);
      window.__streamEndProcessedTurnId = currentTurnId > 0 ? currentTurnId : undefined;
      return;
    }

    // FIX: Extract backend final snapshot from pending updateMessages BEFORE cancelling rAF.
    // The backend's final flush contains the authoritative message state (complete raw blocks).
    // If onStreamEnd cancels the rAF without processing this snapshot, the final message may
    // show incomplete content (e.g., last delta missing) or duplicated content in raw blocks.
    let backendSnapshotContent: string | undefined;
    let backendSnapshotRaw: ClaudeRawMessage | string | undefined = undefined;
    const pendingToolResultMsgs: Array<{ content: string; raw: Record<string, unknown> }> = [];

    // Helper to extract assistant raw from an updateMessages JSON payload.
    const extractAssistantRaw = (json: string): { content?: string; raw?: ClaudeRawMessage | string } => {
      try {
        const parsed = JSON.parse(json) as Array<Record<string, unknown>>;

        // Collect tool_result user messages from the pending snapshot so that
        // completed tool calls are not lost when the rAF is cancelled below.
        for (let i = 0; i < parsed.length; i++) {
          const msg = parsed[i];
          if (msg?.type === 'user' && typeof msg.content === 'string' && msg.content.trim() === '[tool_result]') {
            const raw = msg.raw as Record<string, unknown> | undefined;
            if (raw != null && typeof raw === 'object') {
              pendingToolResultMsgs.push({ content: '[tool_result]', raw });
            }
          }
        }

        // Extract the latest assistant message content and raw.
        for (let i = parsed.length - 1; i >= 0; i--) {
          if (parsed[i]?.type === 'assistant') {
            const rawContent = parsed[i].content;
            const content = typeof rawContent === 'string' ? rawContent : '';
            const rawVal = parsed[i].raw;
            const raw = (rawVal != null && (typeof rawVal === 'object' || typeof rawVal === 'string'))
              ? rawVal as ClaudeRawMessage | string : undefined;
            return { content: content || undefined, raw };
          }
        }
      } catch { /* ignore parse errors */ }
      return {};
    };

    // Primary: try scoped pending update
    if (scopeKey) {
      const pending = consumeScopedPendingUpdate(scopeKey);
      if (typeof pending.json === 'string' && pending.json.length > 0) {
        const extracted = extractAssistantRaw(pending.json);
        backendSnapshotContent = extracted.content;
        backendSnapshotRaw = extracted.raw;
      }
    }

    // Fallback: try window.__pendingUpdateJson (set by messageCallbacks during streaming).
    // This covers text-only CLI turns where the scoped state may not have been populated.
    if (!backendSnapshotRaw && typeof window.__pendingUpdateJson === 'string' && window.__pendingUpdateJson.length > 0) {
      const extracted = extractAssistantRaw(window.__pendingUpdateJson);
      if (!backendSnapshotContent) backendSnapshotContent = extracted.content;
      if (!backendSnapshotRaw) backendSnapshotRaw = extracted.raw;
    }

    if (typeof window.__cancelPendingUpdateMessages === 'function') {
      window.__cancelPendingUpdateMessages();
    }

    // Clear pending rAF callbacks — their content is already in streamingContentRef
    if (contentUpdateTimeoutRef.current != null) {
      clearTimeout(contentUpdateTimeoutRef.current);
      contentUpdateTimeoutRef.current = null;
    }
    if (thinkingUpdateTimeoutRef.current != null) {
      clearTimeout(thinkingUpdateTimeoutRef.current);
      thinkingUpdateTimeoutRef.current = null;
    }

    // Snapshot keys that need collapsing BEFORE they are cleared inside the updater.
    const keysToCollapse = new Set(autoExpandedThinkingKeysRef.current);

    // Snapshot turn start time BEFORE entering the updater
    const turnStartedAt = window.__turnStartedAt;
    window.__turnStartedAt = undefined;
    // Snapshot stream-end time and derived values BEFORE the updater to keep it pure.
    // Date.now() / new Date() inside an updater are impure: React StrictMode double-invokes
    // updaters and would produce two different timestamps for the same stream end.
    const streamEndedAt = Date.now();
    const durationMs = (typeof turnStartedAt === 'number' && turnStartedAt > 0)
      ? streamEndedAt - turnStartedAt
      : undefined;
    const toolResultTimestamp = new Date(streamEndedAt).toISOString();

    // Snapshot streaming state BEFORE clearing refs - used for post-stream merge guard
    const endedStreamingTurnId = streamingTurnIdRef.current;
    const endedStreamingMessageIndex = streamingMessageIndexRef.current;

    // Initialize denied tool ids set if not exists
    if (!window.__deniedToolIds) {
      window.__deniedToolIds = new Set<string>();
    }
    // FIX: Prioritize streaming content over backend snapshot to prevent digit loss
    // Streaming content has all the latest deltas (including the final one just flushed).
    // Backend snapshot might be from an earlier coalescer push and may be incomplete.
    const endedStreamingContent = streamingContentRef.current || backendSnapshotContent || '';
    const endedBackendRaw = backendSnapshotRaw;

    // FIX: Clear streaming refs BEFORE setMessages updater to prevent race conditions.
    //
    // Trade-off analysis:
    // - Original approach: refs cleared inside updater, leverages React batching to ensure
    //   clearing and state update happen together. But this caused timing issues when
    //   deferred operations (rAF, timeout) executed after the updater but before refs were
    //   actually cleared, allowing them to modify the streaming message incorrectly.
    // - New approach: refs cleared outside updater, uses snapshot values inside updater.
    //   This prevents race conditions where deferred updateMessages sees isStreamingRef=false
    //   but streamingMessageIndexRef still points to the old message.
    // - Benefit: More robust handling of async callback ordering, especially important
    //   when JCEF async chains can reorder callbacks unpredictably.
    // - Risk: Minimal, since snapshot values are used inside updater and refs are cleared
    //   synchronously before the updater is scheduled.
    //
    // Streaming state refs (isStreaming flag)
    isStreamingRef.current = false;
    useBackendStreamingRenderRef.current = false;

    // Index refs (message position tracking)
    streamingMessageIndexRef.current = -1;
    streamingTurnIdRef.current = -1;

    // Content buffer refs
    streamingContentRef.current = '';
    streamingThinkingRef.current = '';
    autoExpandedThinkingKeysRef.current.clear();
    if (scopeKey) {
      clearStreamScopeState(scopeKey);
      setActiveStreamScopeKey(null);
    }
    const endedStreamingResponseId = window.__activeStreamingResponseId ?? undefined;
    window.__activeStreamingResponseId = null;

    // Mark that streaming just ended - used by mergeConsecutiveAssistantMessages to
    // distinguish recently-ended streaming messages from true history messages.
    window.__lastStreamEndedTurnId = endedStreamingTurnId;
    window.__lastStreamEndedAt = Date.now();

    // Flush final content and finalize the streaming message.
    // FIX (Issue #1315): Merge interrupted tool detection AND the denied-tool side
    // effect into this single setMessages call.
    //
    // Context: React 18 batches multiple setState calls within the same event handler.
    // Each updater receives the SAME previous state, and React uses only the LAST
    // return value for the final state. Previously a second setMessages() that
    // scanned for interrupted tool_use IDs received stale state and overwrote the
    // updates made here.
    //
    // CRITICAL: the __deniedToolIds mutation MUST also happen inside the updater,
    // not after setMessages() returns. React 18 does NOT run updaters synchronously
    // during the setState call — they run later during the render phase. Any value
    // captured in a closure variable after setMessages() would be empty.
    setMessages((prev) => {
      let newMessages = prev;
      // FIX (Issue #1315 investigation, residual risk A): Prefer the snapshot
      // index, but fall back to a __turnId scan when an interleaved
      // updateMessages reordered/shrank the list so prev[idx] is no longer the
      // streaming assistant. Without this, the final content flush is silently
      // dropped. The re-scan only runs when the primary index is invalid, so the
      // hot path (index still valid) pays no cost.
      let idx = endedStreamingMessageIndex;
      if (!(idx >= 0 && idx < prev.length && prev[idx]?.type === 'assistant')
          && endedStreamingTurnId > 0) {
        for (let i = prev.length - 1; i >= 0; i--) {
          const msg = prev[i];
          if (msg?.type === 'assistant' && msg.__turnId === endedStreamingTurnId) {
            idx = i;
            break;
          }
        }
      }
      if (idx >= 0 && idx < prev.length && prev[idx]?.type === 'assistant') {
        newMessages = [...prev];
        // FIX: Keep __turnId on the message for a short period to prevent
        // incorrect merging with history messages. The __turnId will be
        // removed later when history is loaded or a new turn starts.
        const finalContent = endedStreamingContent || newMessages[idx].content || '';
        // Use backend raw blocks only if they are more complete than the existing raw.
        // The backend snapshot may be from an earlier coalescer flush, so the existing
        // raw (updated by subsequent deltas) could actually be more up-to-date.
        let finalRaw = newMessages[idx].raw;
        if (endedBackendRaw != null) {
          if (getTextLenFromRaw(endedBackendRaw) >= getTextLenFromRaw(finalRaw)) {
            finalRaw = endedBackendRaw;
          }
        }
        // 补 stamp backend snapshot 的整轮用量(turnUsage/turnCostUsd)到 finalRaw。
        // finalRaw 常为前端流式累积版,文本比 backend coalescer 快照更全,故上方按文本长度
        // 二选一往往选中前端版;但前端 raw 从不含 usage(usage 由后端 backfill),会把 backend
        // raw 里的 turnUsage 一并挤掉,消息卡片 token 统计因此永久为空。此处无条件合并用量
        // 字段(纯元数据,不影响文本渲染)。
        if (endedBackendRaw != null && typeof endedBackendRaw === 'object') {
          const backendUsage = endedBackendRaw as Record<string, unknown>;
          if (backendUsage.turnUsage != null || backendUsage.turnCostUsd != null) {
            if (finalRaw != null && typeof finalRaw === 'object') {
              const merged = { ...(finalRaw as Record<string, unknown>) };
              if (backendUsage.turnUsage != null) merged.turnUsage = backendUsage.turnUsage;
              if (backendUsage.turnCostUsd != null) merged.turnCostUsd = backendUsage.turnCostUsd;
              finalRaw = merged as ClaudeRawMessage;
            }
          }
        }
        newMessages[idx] = {
          ...newMessages[idx],
          content: finalContent,
          raw: finalRaw,
          isStreaming: false,
          __assistantResponseStatus: undefined,
          __turnId: endedStreamingTurnId, // Keep __turnId for merge guard
          __responseId: newMessages[idx].__responseId ?? endedStreamingResponseId,
          ...(durationMs != null ? { durationMs } : {}),
          ...(source === 'watchdog' ? { streamEndSource: 'watchdog', streamEndReason: 'stalled' } : {}),
        };
      }

      // FIX: Merge tool_result user messages that were in the pending snapshot
      // but would otherwise be lost when the rAF is cancelled.  Without this,
      // tool cards remain stuck in "pending" spinner state.
      //
      // Runs INDEPENDENTLY of the assistant-patch branch above: a completed
      // tool_result can land in the pending snapshot even when there is no active
      // streaming assistant message to finalize (endedStreamingMessageIndex < 0,
      // e.g. backend-streaming-render paths or a message list mutated between the
      // last delta and stream end).  Coupling it to the assistant branch would
      // silently drop those completed results in exactly the stuck-spinner case
      // this fix targets.
      if (pendingToolResultMsgs.length > 0) {
        // Preserve immutability: lazily clone prev once before the first push so
        // the updater never mutates the previous state array in place (the
        // assistant branch above may have left newMessages === prev).
        if (newMessages === prev) {
          newMessages = [...prev];
        }
        // Build a set of existing tool_use_ids from the current message list
        // to avoid adding duplicate tool_result messages.
        const existingToolResultIds = new Set<string>();
        for (const m of newMessages) {
          const raw = m?.raw as Record<string, unknown> | undefined;
          if (!raw || typeof raw !== 'object') continue;
          const msg = raw.message as Record<string, unknown> | undefined;
          const content = (raw.content ?? msg?.content) as Array<Record<string, unknown>> | undefined;
          if (!Array.isArray(content)) continue;
          for (const block of content) {
            if (block?.type === 'tool_result' && typeof block.tool_use_id === 'string') {
              existingToolResultIds.add(block.tool_use_id);
            }
          }
        }
        // Append only tool_result messages that aren't already present
        for (const trMsg of pendingToolResultMsgs) {
          const raw = trMsg.raw;
          const msg = raw.message as Record<string, unknown> | undefined;
          const content = (raw.content ?? msg?.content) as Array<Record<string, unknown>> | undefined;
          if (!Array.isArray(content)) continue;
          const hasNewToolResult = content.some(
            (block) => block?.type === 'tool_result' && typeof block.tool_use_id === 'string' && !existingToolResultIds.has(block.tool_use_id),
          );
          if (hasNewToolResult) {
            newMessages.push({ ...trMsg, type: 'user' as const, timestamp: toolResultTimestamp });
            // Register the freshly-pushed ids so a duplicate tool_result carrying the same
            // tool_use_id later in this snapshot isn't appended a second time.
            for (const block of content) {
              if (block?.type === 'tool_result' && typeof block.tool_use_id === 'string') {
                existingToolResultIds.add(block.tool_use_id);
              }
            }
          }
        }
      }

      // FIX (Issue #1315): Collect interrupted tool_use IDs and mark them as denied
      // INSIDE this updater. This runs against the fully-merged newMessages (finalized
      // assistant + recovered tool_results), which is the authoritative state — a
      // second setMessages call would only see stale state under React 18 batching.
      //
      // The scan cost matches the pre-fix behavior (collectUnresolvedToolUseIds was
      // always called on stream end); we did NOT add a second pass. On the common
      // fully-resolved turn it returns [] and the for-loop below is a no-op.
      try {
        const interruptedIds = collectUnresolvedToolUseIds(newMessages);
        // __deniedToolIds is initialized at the top of onStreamEnd (alongside the
        // streaming-ref snapshots), so the non-null assertion is safe. Cache the
        // reference to avoid re-reading the window property on each iteration.
        //
        // NOTE: mutating a window global inside an updater is intentionally impure.
        // React StrictMode double-invokes updaters in development, but Set.add() is
        // idempotent — adding the same id twice leaves the Set in the correct state.
        // Moving this mutation outside setMessages() is not feasible: React 18 does
        // not run updaters synchronously, so any closure variable captured after
        // setMessages() returns would still be empty when the for-loop executes.
        const deniedToolIds = window.__deniedToolIds!;
        for (const id of interruptedIds) {
          deniedToolIds.add(id);
        }
      } catch (error) {
        console.error('[Frontend] Failed to collect interrupted tool ids:', error);
      }


      return newMessages;
    });

    // Collapse auto-expanded thinking blocks using the pre-clear snapshot
    if (setExpandedThinking && keysToCollapse.size > 0) {
      setExpandedThinking((prev) => {
        const next = { ...prev };
        keysToCollapse.forEach((key) => {
          next[key] = false;
        });
        return next;
      });
    }

    // React state (not ref) — React batches this with setMessages automatically
    setStreamingActive(false);

    // FIX: onStreamEnd is the authoritative signal that streaming has ended.
    // Reset loading state here to prevent race conditions where showLoading("false")
    // arrives before onStreamEnd and gets ignored by the isStreamingRef guard,
    // while the flush callback's showLoading("false") may be delayed or lost
    // (e.g., due to slow message serialization or multi-hop async chains).
    setLoading(false);
    setLoadingStartTime(null);
    setIsThinking(false);

    // Mark this turn as processed — idempotency guard for dual-path delivery
    window.__streamEndProcessedTurnId = endedStreamingTurnId;
    window.__streamingDeltaRenderTimer = undefined;
  });

  // Streaming heartbeat — lightweight signal from backend during tool execution
  // phases where no content deltas arrive.  Keeps the stall watchdog alive.
  // [归一化] onStreamingHeartbeat → stream.heartbeat(passthrough 直通)
  registerLegacyAlias('onStreamingHeartbeat', DOWNSTREAM.STREAM_HEARTBEAT);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_HEARTBEAT, () => {
    if (isStreamingRef.current && window.__lastStreamActivityAt !== undefined) {
      window.__lastStreamActivityAt = Date.now();
      markScopeActivity(getActiveStreamScopeKey());
    }
  });

  // Permission denied callback — kept as a no-op for backward compatibility.
  //
  // The backend (ClaudeChatWindow.interruptDueToPermissionDenial) always calls
  // onStreamEnd() immediately after this in the same EDT invokeLater block.
  // The merged onStreamEnd updater performs the interrupted-tool scan against
  // the authoritative finalized state, which supersedes anything this handler
  // could do against pre-finalize state. Running a second setMessages here
  // would only produce a wasted re-render (React 18 batches the two calls, and
  // onStreamEnd is the last writer). See Issue #1315 investigation for details.
  // [归一化] onPermissionDenied → stream.permission_denied(passthrough 直通)
  registerLegacyAlias('onPermissionDenied', DOWNSTREAM.STREAM_PERMISSION_DENIED);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_PERMISSION_DENIED, () => {});

  // Block reset callback — clears streaming content refs when a new assistant
  // message starts within an ongoing stream (e.g., after tool_use loop iteration).
  // This prevents cross-turn content merging where new thinking/text deltas
  // would append to previous turn's buffered content.
  // [归一化] onBlockReset → stream.block_reset(passthrough 直通)
  registerLegacyAlias('onBlockReset', DOWNSTREAM.STREAM_BLOCK_RESET);
  subscribePassthroughEvent(DOWNSTREAM.STREAM_BLOCK_RESET, () => {
    if (!isStreamingRef.current) {
      // Stream not active, ignore (could be stale signal after stream ended)
      return;
    }

    const previousScopeKey = getActiveStreamScopeKey();
    const previousScopeState = previousScopeKey ? getOrCreateStreamScopeState(previousScopeKey) : null;

    // Flush the current buffered segment into its existing card before resetting
    // refs. Otherwise a block reset that arrives before the next rAF can lose the
    // last visible chunk or let the next segment overwrite the same card.
    if (streamingMessageIndexRef.current >= 0 && (streamingContentRef.current || streamingThinkingRef.current)) {
      setMessages((prev) => {
        const idx = streamingMessageIndexRef.current;
        if (idx < 0 || idx >= prev.length || prev[idx]?.type !== 'assistant') {
          return prev;
        }
        const next = [...prev];
        next[idx] = patchAssistantForStreaming({
          ...next[idx],
          isStreaming: false,
          __turnId: streamingTurnIdRef.current,
        });
        return next;
      });
    }

    streamingContentRef.current = '';
    streamingThinkingRef.current = '';

    // Reset throttle timeouts to ensure clean state for new deltas
    if (contentUpdateTimeoutRef.current != null) {
      clearTimeout(contentUpdateTimeoutRef.current);
      contentUpdateTimeoutRef.current = null;
    }
    if (thinkingUpdateTimeoutRef.current != null) {
      clearTimeout(thinkingUpdateTimeoutRef.current);
      thinkingUpdateTimeoutRef.current = null;
    }
    // Reset last update timestamps to prevent throttle delays
    lastContentUpdateRef.current = 0;
    lastThinkingUpdateRef.current = 0;
    // Clear auto-expanded thinking keys for the new turn
    autoExpandedThinkingKeysRef.current.clear();

    if (previousScopeState) {
      previousScopeState.isStreaming = false;
      previousScopeState.messageIndex = streamingMessageIndexRef.current;
      previousScopeState.lastActivityAt = Date.now();
    }

    turnIdCounterRef.current += 1;
    streamingTurnIdRef.current = turnIdCounterRef.current;
    const scopeKey = getStreamScopeKey(
      options.currentProviderRef.current,
      options.currentSessionIdRef.current,
      streamingTurnIdRef.current,
    );
    setActiveStreamScopeKey(scopeKey);
    const scopeState = getOrCreateStreamScopeState(scopeKey);
    scopeState.content = '';
    scopeState.thinking = '';
    scopeState.isStreaming = true;
    scopeState.backendRendering = false;
    scopeState.pendingUpdateJson = null;
    scopeState.pendingUpdateSequence = null;
    scopeState.pendingUpdateTimer = null;
    scopeState.lastActivityAt = Date.now();
    scopeState.minAcceptedSequence = 0;

    setMessages((prev) => {
      const nextIndex = prev.length;
      streamingMessageIndexRef.current = nextIndex;
      scopeState.messageIndex = nextIndex;
      return [
        ...prev,
        {
          type: 'assistant',
          content: '',
          isStreaming: true,
          timestamp: new Date().toISOString(),
          __turnId: streamingTurnIdRef.current,
          __responseId: window.__activeStreamingResponseId ?? undefined,
          __suppressStreamingConnectHint: true,
        },
      ];
    });
  });
}
