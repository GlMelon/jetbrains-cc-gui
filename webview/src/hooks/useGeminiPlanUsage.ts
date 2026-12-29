import { useEffect, useMemo, useState } from 'react';
import {
  fetchGeminiPlanUsage,
  subscribeGeminiPlanUsage,
  type GeminiQuotaSnapshot,
} from '../utils/geminiPlanUsageCapabilities';
import { clampPercent, type CapacityWindow, type PlanUsageSnapshot } from '../utils/planUsagePace';
import { usePlanUsageIndicatorState, type PlanUsageIndicatorState } from './usePlanUsageIndicatorState';

// Context-bar refresh cadence. Queries ride the shared Java QuotaReader, which
// dedupes overlapping consumers and pauses 10 minutes after a legacy model turn.
const BAR_POLL_MS = 120_000;

const BUCKET_LABELS: Record<string, string> = {
  'gemini-5h': '5h',
  'gemini-weekly': '7d',
  'gemini-argon-wtu-weekly': 'Argon',
  '3p-5h': '5h',
  '3p-weekly': '7d',
};

const UNAVAILABLE: GeminiQuotaSnapshot = { status: 'unavailable', reasonCode: 'query_failed' };

function isTimestamp(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(new Date(value).getTime());
}

function parseSnapshot(json: string): GeminiQuotaSnapshot {
  const data = JSON.parse(json) as GeminiQuotaSnapshot;
  if (data?.status === 'unavailable' && typeof (data as { reasonCode?: unknown }).reasonCode === 'string') {
    return data;
  }
  if (data?.status !== 'ok' || !isTimestamp(data.fetchedAt) || !Array.isArray(data.windows)) {
    return UNAVAILABLE;
  }
  const byId = new Map<string, { id: string; remainingPercent: number; resetsAt?: number }>();
  for (const row of data.windows) {
    if (!row || typeof row.id !== 'string' || byId.has(row.id)
      || !Number.isFinite(row.remainingPercent) || row.remainingPercent < 0 || row.remainingPercent > 100) continue;
    byId.set(row.id, {
      id: row.id,
      remainingPercent: row.remainingPercent,
      resetsAt: isTimestamp(row.resetsAt) ? row.resetsAt : undefined,
    });
  }
  const windows = [...byId.values()];
  return windows.length ? { status: 'ok', fetchedAt: data.fetchedAt, windows } : UNAVAILABLE;
}

/**
 * Billing family of an Antigravity model slug. `claude-*`/`gpt-*` slugs bill
 * the third-party family; unknown, `auto` or empty follow the CLI's default
 * Gemini routing, so third-party numbers never leak into the bar.
 */
export function geminiBillingFamily(selectedModel?: string): 'gemini' | '3p' {
  const slug = (selectedModel ?? '').trim().toLowerCase();
  return slug.startsWith('claude-') || slug.startsWith('gpt-') ? '3p' : 'gemini';
}

/**
 * Project the account-wide remaining-percent payload onto the shared
 * PlanUsageSnapshot of the context bar: only the selected model's billing
 * family is shown, and remaining becomes used (used = 100 − remaining).
 */
export function planUsageSnapshotFromQuota(quota: GeminiQuotaSnapshot, selectedModel?: string): PlanUsageSnapshot {
  if (quota.status !== 'ok') {
    // No `message`: the shared tooltip already has a translated "unavailable"
    // line, and a hardcoded English sentence would ignore the user's locale.
    return { present: false };
  }
  const family = geminiBillingFamily(selectedModel);
  const windows: CapacityWindow[] = quota.windows
    .filter((window) => window.id.startsWith(family))
    .map((window) => ({
      id: window.id,
      label: BUCKET_LABELS[window.id],
      usedPct: clampPercent(100 - window.remainingPercent),
      resetAt: typeof window.resetsAt === 'number' ? new Date(window.resetsAt).toISOString() : null,
      // Drives the pace time budget; the visible caption comes from BUCKET_LABELS.
      periodType: window.id.endsWith('-5h') ? '5h' : 'weekly',
    }));
  // The 5h window binds the bar when reported; otherwise the reported window stands in.
  const binding = windows.find((window) => window.id.endsWith('-5h')) ?? windows[0];
  return {
    present: windows.length > 0,
    capacityPct: binding?.usedPct,
    resetAt: binding?.resetAt ?? null,
    periodType: binding?.periodType ?? null,
    windows,
    provider: 'gemini',
    source: 'antigravity',
  };
}

/** Read quota for the context bar; refreshes on a fixed cadence while active. */
function useGeminiQuotaPoll(enabled: boolean) {
  const [quota, setQuota] = useState<GeminiQuotaSnapshot | null>(null);

  useEffect(() => {
    if (!enabled) {
      setQuota(null);
      return;
    }
    let disposed = false;
    const unsubscribe = subscribeGeminiPlanUsage((raw) => {
      if (disposed) return;
      // The bridge channel only shape-checks the envelope; validate the rows here.
      try {
        setQuota(parseSnapshot(JSON.stringify(raw)));
      } catch {
        setQuota(UNAVAILABLE);
      }
    });
    fetchGeminiPlanUsage();
    const interval = window.setInterval(() => {
      fetchGeminiPlanUsage();
    }, BAR_POLL_MS);
    return () => {
      disposed = true;
      window.clearInterval(interval);
      unsubscribe();
    };
  }, [enabled]);

  return quota;
}

/**
 * Context-bar feed for the shared PlanUsageIndicator. The snapshot is derived
 * during render: it is a pure function of the held quota and the selected
 * model. Visibility and failure degradation live in the shared state machine.
 */
export function useGeminiPlanUsageIndicator(currentProvider: string, selectedModel?: string): PlanUsageIndicatorState {
  const isGemini = currentProvider === 'gemini';
  const quota = useGeminiQuotaPoll(isGemini);
  const snapshot = useMemo(
    () => (isGemini && quota !== null ? planUsageSnapshotFromQuota(quota, selectedModel) : null),
    [isGemini, quota, selectedModel],
  );
  return usePlanUsageIndicatorState(isGemini, snapshot);
}
