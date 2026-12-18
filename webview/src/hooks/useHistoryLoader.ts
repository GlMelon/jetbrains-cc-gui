import { sendAction } from '../bridge/typed';
import { UPSTREAM } from '../generated/protocol';
import { useEffect } from 'react';

/** Session rows per history page; the backend clamps to its own maximum. */
export const HISTORY_PAGE_SIZE = 100;

/**
 * Requests one history page. The backend slices its (cached) provider
 * session-metadata JSON, so only the requested slice travels to the webview.
 */
export function requestHistoryPage(provider: string, offset: number, pageSize: number = HISTORY_PAGE_SIZE): void {
  sendAction(UPSTREAM.LOAD_HISTORY_PAGE, JSON.stringify({ provider, offset, pageSize }));
}

export function useHistoryLoader(options: { currentView: 'chat' | 'history' | 'settings'; currentProvider: string }): void {
  const { currentView, currentProvider } = options;

  useEffect(() => {
    if (currentView !== 'history') {
      return;
    }

    let historyRetryCount = 0;
    const MAX_HISTORY_RETRIES = 30;
    let currentTimer: ReturnType<typeof setTimeout> | null = null;

    const requestHistoryData = () => {
      if (window.sendToJava) {
        requestHistoryPage(currentProvider, 0);
      } else {
        historyRetryCount++;
        if (historyRetryCount < MAX_HISTORY_RETRIES) {
          currentTimer = setTimeout(requestHistoryData, 100);
        } else {
          console.warn('[Frontend] Failed to load history data: bridge not available after', MAX_HISTORY_RETRIES, 'retries');
        }
      }
    };

    currentTimer = setTimeout(requestHistoryData, 50);

    return () => {
      if (currentTimer) {
        clearTimeout(currentTimer);
      }
    };
  }, [currentView, currentProvider]);
}
