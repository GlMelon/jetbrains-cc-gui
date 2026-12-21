import { vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { useHistoryDirectory, requestTurnDirectoryIndex, validPrompts, validTurnMessages } from './useHistoryDirectory';
import { bridgeHub } from '../bridge';
import { DOWNSTREAM } from '../generated/protocol';

const sendActionMock = vi.fn();

vi.mock('../bridge/typed', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../bridge/typed')>();
  return { ...actual, sendAction: (...args: unknown[]) => sendActionMock(...(args as [])) };
});

function lastSent(): { action: string; payload: Record<string, unknown> } {
  const call = sendActionMock.mock.calls[sendActionMock.mock.calls.length - 1];
  return { action: call[0] as string, payload: JSON.parse(call[1] as string) };
}

function dispatchPageInfo(sessionId: string, fromTurn: number, hasMore: boolean) {
  bridgeHub.dispatch(
    DOWNSTREAM.HISTORY_CODEX_PAGE_INFO,
    JSON.stringify({ pageId: `${sessionId}-page`, sessionId, fromTurn, toTurn: 3, totalTurns: 5, hasMore }),
  );
}

const PROMPTS = [
  { turn: 0, id: 'uuid-0', text: 'earliest question' },
  { turn: 1, id: 'uuid-1', text: 'middle question' },
  { turn: 2, id: 'uuid-2', text: 'loaded question' },
];

it('requestTurnDirectoryIndex resolves from the matching requestId only', async () => {
  sendActionMock.mockClear();
  const pending = requestTurnDirectoryIndex('session-1');
  const sent = lastSent();
  expect(sent.action).toBe('load_turn_directory');
  expect(sent.payload.sessionId).toBe('session-1');

  bridgeHub.dispatch(
    DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
    JSON.stringify({ requestId: 'other-request', sessionId: 'session-1', prompts: [] }),
  );
  bridgeHub.dispatch(
    DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
    JSON.stringify({ requestId: sent.payload.requestId, sessionId: 'session-1', prompts: PROMPTS }),
  );
  const result = await pending;
  expect(result?.prompts).toEqual(PROMPTS);
});

it('times out into null when the backend never answers', async () => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  sendActionMock.mockClear();
  try {
    const pending = requestTurnDirectoryIndex('session-timeout');
    await vi.runAllTimersAsync();
    expect(await pending).toBeNull();
  } finally {
    vi.useRealTimers();
  }
});

it('validPrompts rejects any malformed entry wholesale', () => {
  expect(validPrompts(PROMPTS)?.map((prompt) => prompt.id)).toEqual(['uuid-0', 'uuid-1', 'uuid-2']);
  expect(validPrompts(undefined)).toBeNull();
  expect(validPrompts([{ turn: 0, id: '', text: 'x' }])).toBeNull();
  expect(validPrompts([{ turn: -1, id: 'a', text: 'x' }])).toBeNull();
  expect(validPrompts([{ turn: 1.5, id: 'a', text: 'x' }])).toBeNull();
  expect(validPrompts([{ turn: 0, id: 'a' }])).toBeNull();
});

it('validTurnMessages requires a non-empty array starting with a user message', () => {
  expect(validTurnMessages([{ type: 'user', content: 'q' }])).toHaveLength(1);
  expect(validTurnMessages([{ type: 'assistant', content: 'a' }])).toBeNull();
  expect(validTurnMessages([])).toBeNull();
  expect(validTurnMessages(undefined)).toBeNull();
});

it('indexes on the pagination cursor, filters earlier prompts and seeks a turn', async () => {
  sendActionMock.mockClear();
  const { result } = renderHook(() =>
    useHistoryDirectory({ currentProvider: 'claude', currentSessionId: 'session-1' }),
  );
  expect(result.current.available).toBe(false);

  await act(async () => {
    dispatchPageInfo('session-1', 2, true);
  });
  await act(async () => {});

  expect(lastSent().action).toBe('load_turn_directory');
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({ requestId: lastSent().payload.requestId, sessionId: 'session-1', prompts: PROMPTS }),
    );
  });

  // Only prompts before the paging cursor stay in the directory.
  expect(result.current.earlier.map((prompt) => prompt.id)).toEqual(['uuid-0', 'uuid-1']);
  expect(result.current.available).toBe(true);

  sendActionMock.mockClear();
  await act(async () => {
    result.current.open(result.current.earlier[1]);
  });
  const seek = lastSent();
  expect(seek.action).toBe('load_history_turn');
  expect(seek.payload.turn).toBe(1);
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({
        requestId: seek.payload.requestId,
        sessionId: 'session-1',
        messages: [{ type: 'user', content: 'middle question' }, { type: 'assistant', content: 'a' }],
      }),
    );
  });

  expect(result.current.selection?.prompt.id).toBe('uuid-1');
  expect(result.current.selection?.messages).toHaveLength(2);
  expect(result.current.seekFailed).toBeNull();

  await act(async () => {
    result.current.close();
  });
  expect(result.current.selection).toBeNull();
});

it('marks a failed seek and retries it', async () => {
  sendActionMock.mockClear();
  const { result } = renderHook(() =>
    useHistoryDirectory({ currentProvider: 'codex', currentSessionId: 'session-2' }),
  );
  await act(async () => {
    dispatchPageInfo('session-2', 1, true);
  });
  await act(async () => {});
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({ requestId: lastSent().payload.requestId, sessionId: 'session-2', prompts: PROMPTS }),
    );
  });

  sendActionMock.mockClear();
  await act(async () => {
    result.current.open(result.current.earlier[0]);
  });
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({ requestId: lastSent().payload.requestId, sessionId: 'session-2', error: 'History changed' }),
    );
  });
  expect(result.current.seekFailed?.id).toBe('uuid-0');
  expect(result.current.selection).toBeNull();

  sendActionMock.mockClear();
  await act(async () => {
    result.current.retry();
  });
  const retried = lastSent();
  expect(retried.action).toBe('load_history_turn');
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({
        requestId: retried.payload.requestId,
        sessionId: 'session-2',
        messages: [{ type: 'user', content: 'earliest question' }],
      }),
    );
  });
  expect(result.current.selection?.prompt.id).toBe('uuid-0');
  expect(result.current.seekFailed).toBeNull();
});

it('resets everything when the session switches and ignores stale replies', async () => {
  sendActionMock.mockClear();
  const { result, rerender } = renderHook(
    ({ sessionId }: { sessionId: string | null }) =>
      useHistoryDirectory({ currentProvider: 'claude', currentSessionId: sessionId }),
    { initialProps: { sessionId: 'session-1' } },
  );
  await act(async () => {
    dispatchPageInfo('session-1', 2, true);
  });
  await act(async () => {});
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({ requestId: lastSent().payload.requestId, sessionId: 'session-1', prompts: PROMPTS }),
    );
  });
  expect(result.current.earlier).toHaveLength(2);

  // A reply for the old session must not repopulate state after the switch.
  const staleRequestId = sendActionMock.mock.calls[0][0] as string;
  await act(async () => {
    rerender({ sessionId: 'session-3' });
  });
  await act(async () => {
    bridgeHub.dispatch(
      DOWNSTREAM.HISTORY_DIRECTORY_RESULT,
      JSON.stringify({ requestId: staleRequestId || 'x', sessionId: 'session-1', prompts: PROMPTS }),
    );
  });
  expect(result.current.earlier).toEqual([]);
  expect(result.current.available).toBe(false);
  expect(result.current.selection).toBeNull();
});
