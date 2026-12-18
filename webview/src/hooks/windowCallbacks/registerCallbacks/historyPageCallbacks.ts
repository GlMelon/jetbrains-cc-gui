/**
 * historyPageCallbacks.ts
 *
 * Subscribes to the paged history-list events (HISTORY_PAGE_INFO /
 * HISTORY_PAGE_ERROR). The webview keeps only the requested page: each page
 * response replaces the list wholesale (classic pager, no scroll append),
 * while page-independent metadata (favorites, capabilities) is kept from the
 * previous state when a later page omits it.
 */

import { subscribeEvent } from '../../../bridge/typed';
import { DOWNSTREAM } from '../../../generated/protocol';
import type { UseWindowCallbacksOptions } from '../../useWindowCallbacks';
import type { HistoryData, HistorySessionSummary } from '../../../types';

interface HistoryPagePayloadWire {
  provider?: string;
  offset?: number;
  sessions?: HistorySessionSummary[];
  /** Legacy field: total messages across the provider history. */
  total?: number;
  /** Paged cursor: total session rows across every page. */
  sessionCount?: number;
  hasMore?: boolean;
  success?: boolean;
  favorites?: HistoryData['favorites'];
  capabilities?: HistoryData['capabilities'];
  error?: string;
}

/**
 * Pure page-merge contract shared with the unit tests. Every page replaces
 * the session list; the offset is stored so the view can notice a first-page
 * reload (e.g. the post-turn refresh) and snap its pager back to page 1.
 */
export function mergeHistoryPage(prev: HistoryData | null, payload: HistoryPagePayloadWire): HistoryData {
  return {
    success: payload.success ?? true,
    sessions: payload.sessions ?? [],
    total: payload.total,
    sessionCount: payload.sessionCount,
    offset: payload.offset ?? 0,
    favorites: payload.favorites ?? prev?.favorites,
    capabilities: payload.capabilities ?? prev?.capabilities,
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
    // Keep whatever page is already shown; only flag the error.
    setHistoryData((prev) => ({
      ...(prev ?? { success: false }),
      success: prev?.success ?? false,
      error,
      hasMore: false,
    }));
  });
}
