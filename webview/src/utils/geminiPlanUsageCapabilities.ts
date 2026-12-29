import { sendAction, subscribeEvent } from '../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../generated/protocol';
import { registerLegacyAlias } from '../bridge';
import { createCallbackChannel } from './createCallbackChannel';

export type GeminiQuotaWindow = {
  id: string;
  remainingPercent: number;
  resetsAt?: number;
};

export type GeminiQuotaSnapshot =
  | { status: 'ok'; fetchedAt: number; windows: GeminiQuotaWindow[] }
  | { status: 'unavailable'; reasonCode: string; minimumVersion?: string };

type QuotaListener = (snapshot: GeminiQuotaSnapshot) => void;

function safeParseSnapshot(json: string): GeminiQuotaSnapshot | null {
  try {
    const data = JSON.parse(json) as GeminiQuotaSnapshot;
    if (!data || typeof data !== 'object') return null;
    if (data.status === 'unavailable' && typeof (data as { reasonCode?: unknown }).reasonCode !== 'string') {
      return null;
    }
    if (data.status === 'ok' && !Array.isArray((data as { windows?: unknown }).windows)) {
      return null;
    }
    return data;
  } catch (error) {
    console.error('[geminiPlanUsageCapabilities] Failed to parse snapshot:', error);
    return null;
  }
}

// 创建回调通道
const quotaChannel = createCallbackChannel<GeminiQuotaSnapshot>({
  name: 'geminiPlanUsage',
});

const ensureInstalled = (): void => {
  if (typeof window === 'undefined') return;
  // [归一化] 经 bridgeHub 订阅,替代旧 window.xxx 覆盖。别名每次重注册;订阅只发生一次。
  registerLegacyAlias('updateGeminiPlanUsage', DOWNSTREAM.GEMINI_PLAN_USAGE);
  subscribeEvent(DOWNSTREAM.GEMINI_PLAN_USAGE, (json) => {
    const snapshot = safeParseSnapshot(json as string);
    if (snapshot) quotaChannel.emit(snapshot);
  });
};

// 自动安装 dispatchers
ensureInstalled();

export function subscribeGeminiPlanUsage(listener: QuotaListener): () => void {
  return quotaChannel.subscribe(listener);
}

export function fetchGeminiPlanUsage(): void {
  sendAction(UPSTREAM.GET_GEMINI_PLAN_USAGE);
}
