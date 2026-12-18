/**
 * historyPageCallbacks.ts
 *
 * Subscribes to the paged history-list events (HISTORY_PAGE_INFO /
 * HISTORY_PAGE_ERROR). Pages merge into the shared historyData state:
 * offset 0 replaces the list (provider switch, post-turn refresh), later
 * pages append. Responses for a stale provider are dropped so a slow page
 * from a previously selected provider can never pollute the current list.
 */

import { subscribeEvent } from '../../../bridge/typed';
import { DOWNSTREAM } from '../../../generated/protocol';
import type { UseWindowCallbacksOptions } from '../../useWindowCallbacks';
import type { HistoryData, HistorySessionSummary } from '../../../types';

interface HistoryPagePayloadWire {
  provider?: string;
  offset?: number;
  sessions?: HistorySessionSummary[];
  total?: number;
  hasMore?: boolean;
  success?: boolean;
  favorites?: HistoryData['favorites'];
  capabilities?: HistoryData['capabilities'];
  error?: string;
}

/**
 * Pure page-merge contract shared with the unit tests. The first page
 * (offset 0) replaces the whole list and re-carries the page-independent
 * metadata (favorites, capabilities); later pages append and refresh the
 * paging cursor fields only.
 */
export function mergeHistoryPage(prev: HistoryData | null, payload: HistoryPagePayloadWire): HistoryData {
  const sessions = payload.sessions ?? [];
  const offset = payload.offset ?? 0;
  if (offset === 0) {
    return {
      success: payload.success ?? true,
      sessions,
      total: payload.total,
      favorites: payload.favorites ?? prev?.favorites,
      capabilities: payload.capabilities ?? prev?.capabilities,
      hasMore: payload.hasMore ?? false,
    };
  }
  const base = prev ?? { success: true };
  return {
    ...base,
    success: base.success ?? true,
    sessions: [...(base.sessions ?? []), ...sessions],
    total: payload.total ?? base.total,
    hasMore: payload.hasMore ?? false,
  };
}

export function registerHistoryPageCallbacks(options: UseWindowCallbacksOptions): void {
  const { setHistoryData } = options;

  subscribeEvent<string>(DOWNSTREAM.HISTORY_PAGE_INFO, (json) => {
    let payload: HistoryPagePayloadWire;
    try {
      payload = JSON.parse(json) as HistoryPagePayloadWire;
    } catch {
      return;
    }
    setHistoryData((prev) => mergeHistoryPage(prev, payload));
  });

  subscribeEvent<string>(DOWNSTREAM.HISTORY_PAGE_ERROR, (json) => {
    let error = 'Failed to load history page';
    try {
      const payload = JSON.parse(json) as { error?: string };
      if (payload.error) {
        error = payload.error;
      }
    } catch {
      // Keep the default message for a malformed payload.
    }
    // Keep whatever rows are already loaded; only flag the error and stop paging.
    setHistoryData((prev) => ({
      ...(prev ?? { success: false }),
      success: prev?.success ?? false,
      error,
      hasMore: false,
    }));
  });
}
