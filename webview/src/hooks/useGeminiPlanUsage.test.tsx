import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { GeminiQuotaSnapshot } from '../utils/geminiPlanUsageCapabilities';
import { geminiBillingFamily, planUsageSnapshotFromQuota, useGeminiPlanUsageIndicator } from './useGeminiPlanUsage';

const capabilityMocks = vi.hoisted(() => {
  const state: { listener: ((snapshot: GeminiQuotaSnapshot) => void) | null } = { listener: null };
  return {
    state,
    fetchGeminiPlanUsage: vi.fn(),
    subscribeGeminiPlanUsage: vi.fn((next: (snapshot: GeminiQuotaSnapshot) => void) => {
      state.listener = next;
      return () => { state.listener = null; };
    }),
    push: (snapshot: GeminiQuotaSnapshot) => act(() => { state.listener?.(snapshot); }),
  };
});

vi.mock('../utils/geminiPlanUsageCapabilities', () => ({
  fetchGeminiPlanUsage: capabilityMocks.fetchGeminiPlanUsage,
  subscribeGeminiPlanUsage: capabilityMocks.subscribeGeminiPlanUsage,
}));

const FUTURE_RESET = 4_102_444_800_000;

function snapshotWith(windows: Array<{ id: string; remainingPercent: number }>): GeminiQuotaSnapshot {
  return {
    status: 'ok',
    fetchedAt: 1_790_000_000_000,
    windows: windows.map((entry) => ({ ...entry, resetsAt: FUTURE_RESET })),
  };
}

beforeEach(() => {
  capabilityMocks.fetchGeminiPlanUsage.mockClear();
  capabilityMocks.subscribeGeminiPlanUsage.mockClear();
  capabilityMocks.push = (snapshot) => act(() => { capabilityMocks.state.listener?.(snapshot); });
});

afterEach(() => {
  vi.useRealTimers();
});

describe('geminiBillingFamily', () => {
  it('routes third-party slugs to the 3p family', () => {
    expect(geminiBillingFamily('claude-sonnet-4')).toBe('3p');
    expect(geminiBillingFamily('GPT-5')).toBe('3p');
    expect(geminiBillingFamily('gemini-3-pro')).toBe('gemini');
    expect(geminiBillingFamily(undefined)).toBe('gemini');
    expect(geminiBillingFamily('')).toBe('gemini');
  });
});

describe('planUsageSnapshotFromQuota', () => {
  it('shows only the selected model billing family, flipped to used percent', () => {
    const snapshot = planUsageSnapshotFromQuota(snapshotWith([
      { id: 'gemini-5h', remainingPercent: 70 },
      { id: '3p-5h', remainingPercent: 10 },
    ]), 'gemini-3-pro');
    expect(snapshot.present).toBe(true);
    expect(snapshot.capacityPct).toBe(30);
    expect(snapshot.windows).toHaveLength(1);
    expect(snapshot.windows?.[0].id).toBe('gemini-5h');
    expect(snapshot.provider).toBe('gemini');
    expect(snapshot.source).toBe('antigravity');
  });

  it('binds the 5h window when reported', () => {
    const snapshot = planUsageSnapshotFromQuota(snapshotWith([
      { id: 'gemini-weekly', remainingPercent: 20 },
      { id: 'gemini-5h', remainingPercent: 80 },
    ]), 'gemini-3-pro');
    expect(snapshot.capacityPct).toBe(20);
    expect(snapshot.periodType).toBe('5h');
  });

  it('stays unavailable for a failed query', () => {
    expect(planUsageSnapshotFromQuota({ status: 'unavailable', reasonCode: 'query_failed' }).present).toBe(false);
  });
});

describe('useGeminiPlanUsageIndicator', () => {
  it('stays hidden until a present reading has been shown', () => {
    const { result, rerender } = renderHook(({ provider }) => useGeminiPlanUsageIndicator(provider), {
      initialProps: { provider: 'gemini' },
    });
    expect(result.current.status).toBe('idle');

    capabilityMocks.push({ status: 'unavailable', reasonCode: 'query_failed' });
    rerender({ provider: 'gemini' });
    expect(result.current.status).toBe('idle');

    capabilityMocks.push(snapshotWith([{ id: 'gemini-5h', remainingPercent: 70 }]));
    rerender({ provider: 'gemini' });
    expect(result.current.status).toBe('ready');

    capabilityMocks.push({ status: 'unavailable', reasonCode: 'timeout' });
    rerender({ provider: 'gemini' });
    expect(result.current.status).toBe('unavailable');
  });

  it('never becomes active outside the gemini provider', () => {
    const { result } = renderHook(({ provider }) => useGeminiPlanUsageIndicator(provider), {
      initialProps: { provider: 'claude' },
    });
    capabilityMocks.push(snapshotWith([{ id: 'gemini-5h', remainingPercent: 70 }]));
    expect(result.current.status).toBe('idle');
  });
});
