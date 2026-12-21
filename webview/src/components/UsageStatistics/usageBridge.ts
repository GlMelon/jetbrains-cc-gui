import { sendAction, subscribeEvent } from '../../bridge/typed';
import { DOWNSTREAM, UPSTREAM } from '../../generated/protocol';
import type { Report, ScanProgress, Source, UsageFilter } from './data';

/** Scan progress pushed by usage.scan_update while a scan runs. */
export interface ScanUpdate {
  requestId: string;
  phase: string;
  sources?: Partial<Record<Source, ScanProgress>>;
  updated?: number;
}

let subscribed = false;
const scanListeners = new Set<(update: ScanUpdate) => void>();
const reportListeners = new Set<(requestId: string, report: Report) => void>();
let exportRequest = '';
let exportWaiter: ((ok: boolean | null) => void) | null = null;

function ensureSubscription() {
  if (subscribed) return;
  subscribed = true;
  subscribeEvent<string>(DOWNSTREAM.USAGE_SCAN_UPDATE, (json) => {
    try {
      const update = JSON.parse(json) as ScanUpdate;
      if (update && typeof update === 'object' && typeof update.requestId === 'string') {
        scanListeners.forEach((listener) => listener(update));
      }
    } catch {
      return;
    }
  });
  subscribeEvent<string>(DOWNSTREAM.USAGE_REPORT, (json) => {
    try {
      const payload = JSON.parse(json);
      if (payload && typeof payload.requestId === 'string' && payload.report) {
        reportListeners.forEach((listener) => listener(payload.requestId, payload.report as Report));
      }
    } catch {
      return;
    }
  });
  subscribeEvent<string>(DOWNSTREAM.USAGE_EXPORT_RESULT, (json) => {
    try {
      const payload = JSON.parse(json);
      if (payload && payload.requestId === exportRequest) {
        exportRequest = '';
        const waiter = exportWaiter;
        exportWaiter = null;
        // null means the user dismissed the save dialog; anything else is a plain ok flag.
        waiter?.(payload.ok === undefined ? null : !!payload.ok);
      }
    } catch {
      return;
    }
  });
}

/** Starts a scan; the returned id filters the matching usage.scan_update stream. */
export function newUsageScan(source?: Source): string {
  ensureSubscription();
  const requestId = crypto.randomUUID();
  sendAction(UPSTREAM.GET_USAGE_STATISTICS, JSON.stringify({ requestId, source: source || undefined }));
  return requestId;
}

/** Cancels a running scan (pause semantics); later updates for its id are still filtered by the caller. */
export function cancelUsageScan(requestId: string) {
  if (requestId) sendAction(UPSTREAM.CANCEL_USAGE_SCAN, JSON.stringify({ requestId }));
}

/** Requests a backend-aggregated report; replies arrive on USAGE_REPORT with the same id. */
export function requestUsageReport(filter: UsageFilter): string {
  ensureSubscription();
  const requestId = crypto.randomUUID();
  sendAction(UPSTREAM.GET_USAGE_REPORT, JSON.stringify({ requestId, filter }));
  return requestId;
}

export function subscribeScan(listener: (update: ScanUpdate) => void) {
  ensureSubscription();
  scanListeners.add(listener);
  return () => scanListeners.delete(listener);
}

export function subscribeReport(listener: (requestId: string, report: Report) => void) {
  ensureSubscription();
  reportListeners.add(listener);
  return () => reportListeners.delete(listener);
}

/** Aggregates on the backend and saves through a save-file dialog; null when the dialog was dismissed. */
export function exportUsageCsv(filter: UsageFilter): Promise<boolean | null> {
  ensureSubscription();
  return new Promise((resolve) => {
    exportRequest = crypto.randomUUID();
    exportWaiter = resolve;
    sendAction(UPSTREAM.EXPORT_USAGE_CSV, JSON.stringify({ requestId: exportRequest, filter }));
    // The dialog blocks the backend until the user decides; no answer by then is a failure.
    setTimeout(() => {
      if (exportRequest) {
        exportRequest = '';
        const waiter = exportWaiter;
        exportWaiter = null;
        waiter?.(false);
      }
    }, 120000);
  });
}
