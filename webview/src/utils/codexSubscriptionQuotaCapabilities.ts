import { sendAction, subscribeEvent } from '../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../generated/protocol';
import { registerLegacyAlias } from '../bridge';
import { createCallbackChannel } from './createCallbackChannel';

export interface CodexSubscriptionQuotaWindow {
  windowLabel: string;
  windowHours: number;
  usedPercent?: number | null;
  remainingPercent?: number | null;
  resetsAt?: number | null;
  usedTokens: number;
  limitTokens?: number | null;
  remainingTokens?: number | null;
  usedCost?: number | null;
  sessionCount?: number;
  lastUpdated?: number;
  source?: string;
}

export interface CodexSubscriptionQuotaSnapshot {
  status: 'ok' | 'unavailable' | 'error';
  fetchedAt: number;
  source?: string;
  error?: string;
  /** Cached reading returned after a failed refresh. */
  stale?: boolean;
  /** Machine-readable reason for unavailability, e.g. 'api_key_mode'. */
  reasonCode?: string;
  /** Plan tier reported by the account, shown in the usage tooltip. */
  planType?: string;
  windows: {
    fiveHour: CodexSubscriptionQuotaWindow;
    weekly: CodexSubscriptionQuotaWindow;
  };
}

type QuotaListener = (snapshot: CodexSubscriptionQuotaSnapshot) => void;

function safeParseSnapshot(json: string): CodexSubscriptionQuotaSnapshot | null {
  try {
    const parsed = JSON.parse(json) as CodexSubscriptionQuotaSnapshot;
    if (!parsed || typeof parsed !== 'object') {
      return null;
    }
    if (!parsed.windows?.fiveHour || !parsed.windows?.weekly) {
      return null;
    }
    return parsed;
  } catch (error) {
    console.error('[codexSubscriptionQuotaCapabilities] Failed to parse snapshot:', error);
    return null;
  }
}

// 创建回调通道
const quotaChannel = createCallbackChannel<CodexSubscriptionQuotaSnapshot>({
  name: 'codexSubscriptionQuota',
});

const ensureInstalled = (): void => {
  if (typeof window === 'undefined') return;
  // [归一化] 经 bridgeHub 订阅,替代旧 window.xxx 覆盖。别名每次重注册;订阅只发生一次。
  registerLegacyAlias('updateCodexSubscriptionQuota', DOWNSTREAM.CODEX_SUBSCRIPTION_QUOTA);
  subscribeEvent(DOWNSTREAM.CODEX_SUBSCRIPTION_QUOTA, (json) => {
    const snapshot = safeParseSnapshot(json as string);
    if (snapshot) quotaChannel.emit(snapshot);
  });
};

// 自动安装 dispatchers
ensureInstalled();

export function subscribeCodexSubscriptionQuota(listener: QuotaListener): () => void {
  return quotaChannel.subscribe(listener);
}

export function fetchCodexSubscriptionQuota(): void {
  sendAction(UPSTREAM.GET_CODEX_SUBSCRIPTION_QUOTA);
}
