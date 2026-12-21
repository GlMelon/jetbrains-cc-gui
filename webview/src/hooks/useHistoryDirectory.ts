import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { sendAction, subscribeEvent } from '../bridge/typed';
import {
  DOWNSTREAM,
  UPSTREAM,
  type HistoryDirectoryRequestPayloadWire,
  type HistoryDirectoryResultPayloadWire,
} from '../generated/protocol';

/**
 * 提问目录(B2 跨分页提问导航)前端通道:索引/seek 两个上行 action + 一个下行
 * 结果事件,按 requestId 关联(steerBridge 同款 pending-map 范式)。超时与失败
 * 都按 failed 收尾可重试——后端承诺所有路径必应答,超时只是链路兜底。
 */

export interface DirectoryPrompt {
  turn: number;
  id: string;
  text: string;
}

export interface HistoryDirectorySelection {
  prompt: DirectoryPrompt;
  messages: unknown[];
}

const DIRECTORY_TIMEOUT_MS = 30_000;

const pending = new Map<string, (result: HistoryDirectoryResultPayloadWire | null) => void>();

let subscribed = false;
function ensureSubscription() {
  if (subscribed) return;
  subscribed = true;
  subscribeEvent<string>(DOWNSTREAM.HISTORY_DIRECTORY_RESULT, (json) => {
    let result: HistoryDirectoryResultPayloadWire;
    try {
      result = JSON.parse(json) as HistoryDirectoryResultPayloadWire;
    } catch {
      return;
    }
    if (!result || typeof result.requestId !== 'string') return;
    const waiter = pending.get(result.requestId);
    if (waiter) {
      pending.delete(result.requestId);
      waiter(result);
    }
  });
}

function requestDirectory(
  upstream: typeof UPSTREAM[keyof typeof UPSTREAM],
  payload: Omit<HistoryDirectoryRequestPayloadWire, 'requestId'>,
): Promise<HistoryDirectoryResultPayloadWire | null> {
  ensureSubscription();
  return new Promise((resolve) => {
    const requestId = crypto.randomUUID();
    const timer = setTimeout(() => {
      pending.delete(requestId);
      resolve(null);
    }, DIRECTORY_TIMEOUT_MS);
    pending.set(requestId, (result) => {
      pending.delete(requestId);
      clearTimeout(timer);
      resolve(result);
    });
    sendAction(upstream, JSON.stringify({ ...payload, requestId }));
  });
}

/** 索引请求:整场会话的 human user 提问清单。 */
export function requestTurnDirectoryIndex(sessionId: string) {
  return requestDirectory(UPSTREAM.LOAD_TURN_DIRECTORY, { sessionId });
}

/** seek 请求:第 turn 轮的完整消息区间(含该轮全部工具往返)。 */
export function requestHistoryTurn(sessionId: string, turn: number) {
  return requestDirectory(UPSTREAM.LOAD_HISTORY_TURN, { sessionId, turn });
}

/** 严格判型(steerBridge 同款):索引响应的每一条都要形合法,任何一条坏形整批拒绝。 */
export function validPrompts(value: unknown): DirectoryPrompt[] | null {
  if (!Array.isArray(value)) return null;
  const prompts: DirectoryPrompt[] = [];
  for (const item of value) {
    if (!item || typeof item !== 'object') return null;
    const record = item as Record<string, unknown>;
    if (typeof record.id !== 'string' || record.id.length === 0) return null;
    if (typeof record.text !== 'string') return null;
    if (
      typeof record.turn !== 'number' ||
      !Number.isSafeInteger(record.turn) ||
      record.turn < 0
    ) {
      return null;
    }
    prompts.push({ turn: record.turn, id: record.id, text: record.text });
  }
  return prompts;
}

/** 严格判型:seek 响应必须非空且首条是 user 消息(轮起点)。 */
export function validTurnMessages(value: unknown): unknown[] | null {
  if (!Array.isArray(value) || value.length === 0) return null;
  const first = value[0] as { type?: unknown } | null;
  if (!first || typeof first !== 'object' || first.type !== 'user') return null;
  return value;
}

export interface HistoryDirectoryPageInfo {
  sessionId: string;
  fromTurn: number;
  hasMore: boolean;
  totalTurns: number;
}

export interface HistoryDirectoryController {
  /** 有未加载的更早提问时才可用(能力由后端分页游标 hasMore 推导,前端不判定)。 */
  available: boolean;
  /** 当前分页游标之前的提问(随向前翻页自动收缩)。 */
  earlier: DirectoryPrompt[];
  indexing: boolean;
  indexFailed: boolean;
  seeking: boolean;
  seekFailed: DirectoryPrompt | null;
  selection: HistoryDirectorySelection | null;
  open: (prompt: DirectoryPrompt) => void;
  close: () => void;
  retry: () => void;
}

interface UseHistoryDirectoryOptions {
  currentProvider: string;
  currentSessionId: string | null;
}

export function useHistoryDirectory({
  currentProvider,
  currentSessionId,
}: UseHistoryDirectoryOptions): HistoryDirectoryController {
  const [entries, setEntries] = useState<DirectoryPrompt[]>([]);
  const [pageInfo, setPageInfo] = useState<HistoryDirectoryPageInfo | null>(null);
  const [indexing, setIndexing] = useState(false);
  const [indexFailed, setIndexFailed] = useState(false);
  const [seeking, setSeeking] = useState(false);
  const [seekFailed, setSeekFailed] = useState<DirectoryPrompt | null>(null);
  const [selection, setSelection] = useState<HistoryDirectorySelection | null>(null);

  const sessionIdRef = useRef(currentSessionId);
  sessionIdRef.current = currentSessionId;
  const requestedSessionRef = useRef<string | null>(null);
  const seekSerialRef = useRef(0);

  // 会话/provider 切换:全部状态归零(含分页游标缓存,新会话的 page.info 重新灌入)。
  useEffect(() => {
    requestedSessionRef.current = null;
    seekSerialRef.current += 1;
    setEntries([]);
    setPageInfo(null);
    setIndexing(false);
    setIndexFailed(false);
    setSeeking(false);
    setSeekFailed(null);
    setSelection(null);
  }, [currentProvider, currentSessionId]);

  // 分页游标:与 MessageList 订阅同一事件(bridgeHub 广播),只取目录所需字段。
  useEffect(() => {
    const unsubscribe = subscribeEvent<string>(DOWNSTREAM.HISTORY_CODEX_PAGE_INFO, (json) => {
      let payload: HistoryDirectoryPageInfo;
      try {
        payload = JSON.parse(json) as HistoryDirectoryPageInfo;
      } catch {
        return;
      }
      if (!payload || payload.sessionId !== sessionIdRef.current) return;
      if (typeof payload.fromTurn !== 'number' || typeof payload.hasMore !== 'boolean') return;
      setPageInfo({
        sessionId: payload.sessionId,
        fromTurn: payload.fromTurn,
        hasMore: payload.hasMore,
        totalTurns:
          typeof payload.totalTurns === 'number' ? payload.totalTurns : 0,
      });
    });
    return unsubscribe;
  }, []);

  // 索引:分页游标报告 hasMore 的会话读一次(会话切换由重置 effect 的 ref 守门)。
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!currentSessionId || !pageInfo || pageInfo.sessionId !== currentSessionId) return;
    if (!pageInfo.hasMore || requestedSessionRef.current === currentSessionId) return;
    requestedSessionRef.current = currentSessionId;
    setIndexing(true);
    setIndexFailed(false);
    void requestTurnDirectoryIndex(currentSessionId).then((result) => {
      if (sessionIdRef.current !== currentSessionId) return;
      const prompts = result && !result.error ? validPrompts(result.prompts) : null;
      if (prompts) {
        setEntries(prompts);
      } else {
        setIndexFailed(true);
      }
      setIndexing(false);
    });
  }, [attempt, currentSessionId, pageInfo]);

  const open = useCallback((prompt: DirectoryPrompt) => {
    const sessionId = sessionIdRef.current;
    if (!sessionId) return;
    const serial = ++seekSerialRef.current;
    setSeeking(true);
    setSeekFailed(null);
    void requestHistoryTurn(sessionId, prompt.turn).then((result) => {
      if (serial !== seekSerialRef.current || sessionIdRef.current !== sessionId) return;
      const messages = result && !result.error ? validTurnMessages(result.messages) : null;
      if (messages) {
        setSelection({ prompt, messages });
      } else {
        setSeekFailed(prompt);
      }
      setSeeking(false);
    });
  }, []);

  const close = useCallback(() => {
    seekSerialRef.current += 1;
    setSeeking(false);
    setSeekFailed(null);
    setSelection(null);
  }, []);

  const retry = useCallback(() => {
    if (seekFailed) {
      open(seekFailed);
      return;
    }
    if (indexFailed) {
      requestedSessionRef.current = null;
      setAttempt((prev) => prev + 1);
    }
  }, [indexFailed, open, seekFailed]);

  const earlier = useMemo(() => {
    if (!pageInfo || pageInfo.sessionId !== currentSessionId) return [];
    return entries.filter((entry) => entry.turn < pageInfo.fromTurn);
  }, [currentSessionId, entries, pageInfo]);

  const available = Boolean(
    pageInfo &&
      currentSessionId &&
      pageInfo.sessionId === currentSessionId &&
      pageInfo.hasMore &&
      earlier.length > 0,
  );

  return {
    available,
    earlier,
    indexing,
    indexFailed,
    seeking,
    seekFailed,
    selection,
    open,
    close,
    retry,
  };
}
