import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSessionManagement } from './useSessionManagement';
import { sendAction } from '../bridge/typed';
import { UPSTREAM } from '../generated/protocol';
import type { HistoryData } from '../types';

vi.mock('../bridge/typed', () => ({
  sendAction: vi.fn(),
}));

const sendActionMock = vi.mocked(sendAction);

function baseOptions(overrides: {
  loading?: boolean;
  currentSessionId?: string | null;
}) {
  return {
    messages: [],
    loading: overrides.loading ?? false,
    historyData: {
      success: true,
      sessions: [
        { sessionId: 's1', title: 'T1', messageCount: 1 },
        { sessionId: 's2', title: 'T2', messageCount: 2 },
      ],
    } as HistoryData,
    currentSessionId: overrides.currentSessionId ?? null,
    setHistoryData: vi.fn(),
    setMessages: vi.fn(),
    setCurrentView: vi.fn(),
    setCurrentSessionId: vi.fn(),
    setCustomSessionTitle: vi.fn(),
    setUsagePercentage: vi.fn(),
    setUsageUsedTokens: vi.fn(),
    setUsageMaxTokens: vi.fn(),
    setTokenDetail: vi.fn(),
    setStatus: vi.fn(),
    setLoading: vi.fn(),
    setIsThinking: vi.fn(),
    setStreamingActive: vi.fn(),
    clearToasts: vi.fn(),
    addToast: vi.fn(),
    t: ((key: string) => key) as never,
  };
}

describe('loadHistorySession same-session guard', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    sendActionMock.mockClear();
    (window as unknown as Record<string, unknown>).__sessionTransitioning = false;
    (window as unknown as Record<string, unknown>).__sessionTransitionToken = null;
    (window as unknown as Record<string, unknown>).__resetTransientUiState = undefined;
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('keeps the live session when re-opening the active session mid-turn', () => {
    const setCurrentView = vi.fn();
    const options = baseOptions({ loading: true, currentSessionId: 's1' });
    options.setCurrentView = setCurrentView;

    const { result } = renderHook(() => useSessionManagement(options));

    act(() => {
      result.current.loadHistorySession('s1', 'codex');
    });

    // The live turn must survive: no interrupt, no destructive LOAD_SESSION.
    expect(sendActionMock).not.toHaveBeenCalled();
    expect(setCurrentView).toHaveBeenCalledWith('chat');
  });

  it('keeps the full reload when re-opening the active session while idle', () => {
    const options = baseOptions({ loading: false, currentSessionId: 's1' });

    const { result } = renderHook(() => useSessionManagement(options));

    act(() => {
      result.current.loadHistorySession('s1', 'codex');
    });

    expect(sendActionMock).toHaveBeenCalledWith(
      UPSTREAM.LOAD_SESSION,
      expect.stringContaining('"sessionId":"s1"'),
    );
  });

  it('still interrupts and reloads when opening a different session mid-turn', () => {
    const options = baseOptions({ loading: true, currentSessionId: 's1' });

    const { result } = renderHook(() => useSessionManagement(options));

    act(() => {
      result.current.loadHistorySession('s2', 'codex');
    });

    const types = sendActionMock.mock.calls.map((call) => call[0]);
    expect(types).toContain(UPSTREAM.INTERRUPT_SESSION);
    expect(types).toContain(UPSTREAM.LOAD_SESSION);
  });
});

describe('deleteHistorySession total handling', () => {
  beforeEach(() => {
    sendActionMock.mockClear();
    (window as unknown as Record<string, unknown>).__sessionTransitioning = false;
    (window as unknown as Record<string, unknown>).__sessionTransitionToken = null;
    (window as unknown as Record<string, unknown>).__resetTransientUiState = undefined;
  });

  const createOptions = (initialData: HistoryData) => {
    const options = baseOptions({ currentSessionId: null });
    let historyData = initialData;
    options.historyData = historyData;
    options.setHistoryData = vi.fn((update: HistoryData | null | ((current: HistoryData | null) => HistoryData | null)) => {
      if (typeof update === 'function') {
        const next = update(historyData);
        if (next) {
          historyData = next;
          options.historyData = next;
        }
      }
    });
    return { options, getHistoryData: () => historyData };
  };

  it('keeps an unknown total unknown when deleting a session without message counts', () => {
    const { options, getHistoryData } = createOptions({ success: true, sessions: [
      { sessionId: 'first', title: 'First' },
      { sessionId: 'second', title: 'Second' },
    ] });

    const { result } = renderHook(() => useSessionManagement(options));

    act(() => { result.current.deleteHistorySession('first'); });
    expect(getHistoryData().total).toBeUndefined();
    expect(getHistoryData().sessions?.map(session => session.sessionId)).toEqual(['second']);
  });

  it('decrements a known total by the deleted session count', () => {
    const { options, getHistoryData } = createOptions({ success: true, total: 3, sessions: [
      { sessionId: 'first', title: 'First', messageCount: 1 },
      { sessionId: 'second', title: 'Second', messageCount: 2 },
    ] });

    const { result } = renderHook(() => useSessionManagement(options));

    act(() => { result.current.deleteHistorySession('second'); });
    expect(getHistoryData().total).toBe(1);
    expect(getHistoryData().sessions?.map(session => session.sessionId)).toEqual(['first']);
  });
});
