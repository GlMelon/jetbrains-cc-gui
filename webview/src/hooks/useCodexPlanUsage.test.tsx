import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { CodexSubscriptionQuotaSnapshot } from '../utils/codexSubscriptionQuotaCapabilities';
import { planUsageSnapshotFromCodexQuota, useCodexPlanUsageIndicator, useCodexSubscriptionQuota } from './useCodexPlanUsage';

const capabilityMocks = vi.hoisted(() => {
  const state: { listener: ((snapshot: CodexSubscriptionQuotaSnapshot | null) => void) | null } = { listener: null };
  return {
    state,
    fetchCodexSubscriptionQuota: vi.fn(),
    subscribeCodexSubscriptionQuota: vi.fn((next: (snapshot: CodexSubscriptionQuotaSnapshot | null) => void) => {
      state.listener = next;
      return () => { state.listener = null; };
    }),
    push: (snapshot: CodexSubscriptionQuotaSnapshot | null) => { state.listener?.(snapshot); },
  };
});

vi.mock('../utils/codexSubscriptionQuotaCapabilities', () => ({
  fetchCodexSubscriptionQuota: capabilityMocks.fetchCodexSubscriptionQuota,
  subscribeCodexSubscriptionQuota: capabilityMocks.subscribeCodexSubscriptionQuota,
}));

// The bar compares resets with the real clock, so fixtures must stay in its future.
const FUTURE_RESET = 4_102_444_800_000;

function snapshotWith(overrides: Partial<CodexSubscriptionQuotaSnapshot> = {}): CodexSubscriptionQuotaSnapshot {
  return {
    status: 'ok',
    fetchedAt: 1_790_000_000_000,
    source: 'session',
    windows: {
      fiveHour: { windowLabel: '5h', windowHours: 5, usedPercent: 30, resetsAt: FUTURE_RESET, usedTokens: 0 },
      weekly: { windowLabel: 'weekly', windowHours: 168, usedPercent: 10, usedTokens: 0 },
    },
    ...overrides,
  };
}

/** Mirrors the Java unavailable payload, whose windows carry no percent. */
function unavailableSnapshot(reason: string, extras: Partial<CodexSubscriptionQuotaSnapshot> = {}): CodexSubscriptionQuotaSnapshot {
  return {
    status: 'unavailable',
    fetchedAt: 1_790_000_000_000,
    source: 'none',
    error: reason,
    windows: {
      fiveHour: { windowLabel: '5h', windowHours: 5, usedPercent: null, usedTokens: 0 },
      weekly: { windowLabel: 'weekly', windowHours: 168, usedPercent: null, usedTokens: 0 },
    },
    ...extras,
  };
}

beforeEach(() => {
    capabilityMocks.fetchCodexSubscriptionQuota.mockClear();
    capabilityMocks.subscribeCodexSubscriptionQuota.mockClear();
    capabilityMocks.push = (snapshot) => act(() => { capabilityMocks.state.listener?.(snapshot); });
});

afterEach(() => {
  vi.useRealTimers();
});

describe('planUsageSnapshotFromCodexQuota', () => {
  it('binds the five-hour window and labels windows for the chip cycle', () => {
    const snapshot = planUsageSnapshotFromCodexQuota(snapshotWith());
    expect(snapshot.present).toBe(true);
    expect(snapshot.capacityPct).toBe(30);
    expect(snapshot.periodType).toBe('5h');
    expect(snapshot.resetAt).toBe(new Date(FUTURE_RESET).toISOString());
    expect(snapshot.windows?.map((window) => [window.id, window.periodType])).toEqual([['codex-5h', '5h'], ['codex-weekly', '7d']]);
    expect(snapshot.level).toBeUndefined();
  });

  it('carries the plan tier as the tooltip level', () => {
    const snapshot = planUsageSnapshotFromCodexQuota(snapshotWith({ planType: 'pro' }));
    expect(snapshot.level).toBe('pro');
  });

  it('marks stale cache copies from the payload', () => {
    expect(planUsageSnapshotFromCodexQuota(snapshotWith({ stale: true })).stale).toBe(true);
  });

  it('drops a window whose reset has already passed instead of overstating usage', () => {
    const now = FUTURE_RESET + 1_000;
    const snapshot = planUsageSnapshotFromCodexQuota(snapshotWith(), now);
    expect(snapshot.capacityPct).toBe(10);
    expect(snapshot.windows).toHaveLength(1);
  });

  it('derives usedPercent from the remaining share of older payloads', () => {
    const payload = snapshotWith();
    payload.windows.fiveHour.usedPercent = null;
    payload.windows.fiveHour.remainingPercent = 70;
    const snapshot = planUsageSnapshotFromCodexQuota(payload);
    expect(snapshot.capacityPct).toBe(30);
  });

  it('stays unavailable in api_key_mode even when a cached reading exists', () => {
    expect(planUsageSnapshotFromCodexQuota(snapshotWith({ reasonCode: 'api_key_mode' })).present).toBe(false);
  });

  it('labels an oversized slot by its real period', () => {
    const payload = snapshotWith();
    payload.windows.weekly.windowHours = 720;
    const snapshot = planUsageSnapshotFromCodexQuota(payload);
    expect(snapshot.windows?.[1].periodType).toBe('30d');
  });
});

describe('useCodexSubscriptionQuota', () => {
  it('fetches once on mount and forwards pushed snapshots', () => {
    const { result } = renderHook(() => useCodexSubscriptionQuota());
    expect(result.current).toBeUndefined();
    expect(capabilityMocks.fetchCodexSubscriptionQuota).toHaveBeenCalledTimes(1);

    capabilityMocks.push(snapshotWith());
    expect(result.current?.status).toBe('ok');
    expect(result.current?.windows.fiveHour.usedPercent).toBe(30);
  });

  it('keeps polling at the given period', () => {
    vi.useFakeTimers();
    renderHook(() => useCodexSubscriptionQuota(120_000));
    expect(capabilityMocks.fetchCodexSubscriptionQuota).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(240_000);
    expect(capabilityMocks.fetchCodexSubscriptionQuota).toHaveBeenCalledTimes(3);
  });
});

describe('useCodexPlanUsageIndicator', () => {
  it('stays hidden until a present reading has been shown', () => {
    const { result, rerender } = renderHook(({ provider }) => useCodexPlanUsageIndicator(provider), {
      initialProps: { provider: 'codex' },
    });
    expect(result.current.status).toBe('idle');

    capabilityMocks.push(unavailableSnapshot('read failed'));
    rerender({ provider: 'codex' });
    expect(result.current.status).toBe('idle');

    capabilityMocks.push(snapshotWith());
    rerender({ provider: 'codex' });
    expect(result.current.status).toBe('ready');

    capabilityMocks.push(unavailableSnapshot('read failed'));
    rerender({ provider: 'codex' });
    expect(result.current.status).toBe('unavailable');
  });

  it('never becomes active outside the codex provider', () => {
    const { result } = renderHook(({ provider }) => useCodexPlanUsageIndicator(provider), {
      initialProps: { provider: 'claude' },
    });
    capabilityMocks.push(snapshotWith());
    expect(result.current.status).toBe('idle');
  });
});
