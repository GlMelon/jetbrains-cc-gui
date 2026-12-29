import { useEffect, useMemo, useState } from 'react';
import {
  fetchCodexSubscriptionQuota,
  subscribeCodexSubscriptionQuota,
  type CodexSubscriptionQuotaSnapshot,
  type CodexSubscriptionQuotaWindow,
} from '../utils/codexSubscriptionQuotaCapabilities';
import { clampPercent, type CapacityWindow, type PlanUsageSnapshot } from '../utils/planUsagePace';
import { usePlanUsageIndicatorState, type PlanUsageIndicatorState } from './usePlanUsageIndicatorState';

const BAR_POLL_MS = 120_000;
/** A failed or expired read keeps the bar visible with no numbers. */
const UNAVAILABLE: PlanUsageSnapshot = { present: false };

/** Bar windows in display order; the five-hour window binds the top level. */
const BAR_WINDOWS = [
  { key: 'fiveHour', id: 'codex-5h', defaultHours: 5 },
  { key: 'weekly', id: 'codex-weekly', defaultHours: 168 },
] as const;

/** The short window is the one that runs out first, so it owns the top-level number. */
const BINDING_WINDOW_ID = 'codex-5h';

function toIsoReset(resetsAt: CodexSubscriptionQuotaWindow['resetsAt']): string | null {
  if (typeof resetsAt !== 'number') return null;
  const reset = new Date(resetsAt);
  return Number.isFinite(reset.getTime()) ? reset.toISOString() : null;
}

/** The span the payload reports (5h, 7d, 30d); the API can resize a slot's window. */
function periodOf(windowHours: number | undefined, defaultHours: number): string {
  const hours = typeof windowHours === 'number' && Number.isFinite(windowHours) && windowHours > 0 ? windowHours : defaultHours;
  return hours % 24 === 0 ? `${hours / 24}d` : `${hours}h`;
}

function usedPercentOf(entry: CodexSubscriptionQuotaWindow): number | null {
  if (typeof entry.usedPercent === 'number' && Number.isFinite(entry.usedPercent)) {
    return clampPercent(entry.usedPercent);
  }
  // Older snapshots only carry the remaining share.
  if (typeof entry.remainingPercent === 'number' && Number.isFinite(entry.remainingPercent)) {
    return clampPercent(100 - entry.remainingPercent);
  }
  return null;
}

/**
 * Project the subscription payload onto the shared context-bar indicator.
 */
export function planUsageSnapshotFromCodexQuota(quota: CodexSubscriptionQuotaSnapshot, now = Date.now()): PlanUsageSnapshot {
  if (quota.status !== 'ok' || quota.reasonCode === 'api_key_mode') return UNAVAILABLE;

  const windows: CapacityWindow[] = [];
  for (const spec of BAR_WINDOWS) {
    const entry = quota.windows[spec.key];
    const usedPct = usedPercentOf(entry);
    if (usedPct === null) continue;
    // A window that has already reset starts from zero; a cached reading of it would overstate usage.
    if (typeof entry.resetsAt === 'number' && entry.resetsAt > 0 && entry.resetsAt <= now) continue;
    const period = periodOf(entry.windowHours, spec.defaultHours);
    windows.push({
      id: spec.id,
      usedPct,
      resetAt: toIsoReset(entry.resetsAt),
      periodType: period,
    });
  }
  const binding = windows.find((candidate) => candidate.id === BINDING_WINDOW_ID) ?? windows[0];
  return {
    present: windows.length > 0,
    capacityPct: binding?.usedPct,
    resetAt: binding?.resetAt ?? null,
    periodType: binding?.periodType ?? null,
    windows,
    provider: 'codex',
    source: quota.source,
    stale: quota.stale,
    // The shared tooltip uses the level field for the account tier.
    level: quota.planType,
  };
}

/**
 * Poll while the input bar is mounted. The first reply fills the state;
 * unavailable snapshots (read failed, expired) arrive as payloads, so a
 * `null` never shows up in this local fetch/subscribe wiring.
 */
export function useCodexSubscriptionQuota(pollMs?: number) {
  const [quota, setQuota] = useState<CodexSubscriptionQuotaSnapshot | null>();

  useEffect(() => {
    let disposed = false;
    const unsubscribe = subscribeCodexSubscriptionQuota((snapshot) => {
      if (!disposed) setQuota(snapshot);
    });
    fetchCodexSubscriptionQuota();
    const interval = pollMs === undefined ? undefined : window.setInterval(() => {
      fetchCodexSubscriptionQuota();
    }, pollMs);
    return () => {
      disposed = true;
      if (interval !== undefined) window.clearInterval(interval);
      unsubscribe();
    };
  }, [pollMs]);

  return quota;
}

/** Poll while the current conversation can use the Codex CLI subscription. */
export function useCodexPlanUsageIndicator(currentProvider: string): PlanUsageIndicatorState {
  const active = currentProvider === 'codex';
  const quota = useCodexSubscriptionQuota(active ? BAR_POLL_MS : undefined);
  const snapshot = useMemo(() => {
    if (!active || quota === undefined || quota?.reasonCode === 'api_key_mode') return null;
    return quota === null ? UNAVAILABLE : planUsageSnapshotFromCodexQuota(quota);
  }, [active, quota]);

  // API-key mode forgets any previous reading because it has no subscription.
  return usePlanUsageIndicatorState(snapshot !== null, snapshot);
}
