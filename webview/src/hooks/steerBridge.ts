import { sendAction, subscribeEvent } from '../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../generated/protocol';

/**
 * steer(B1 mid-turn 注入)typed 通道:
 * 上行 steer_queued_message {requestId, message},下行 steer.result 结算回执
 * (requestId 匹配)。结算超时按 undelivered 收尾(消息留在队列,可手动 send-now)。
 */
export interface SteerResult {
  requestId: string;
  status: 'steered' | 'undelivered' | 'rejected';
  reason: string;
}

/** steer 结算是轮收尾的有界路径(cancel 往返 + 上游通道受理);留足余量。 */
const STEER_TIMEOUT_MS = 15_000;

const pending = new Map<string, (result: SteerResult) => void>();

let subscribed = false;
function ensureSubscription() {
  if (subscribed) return;
  subscribed = true;
  subscribeEvent<string>(DOWNSTREAM.STEER_RESULT, (json) => {
    let result: SteerResult;
    try {
      result = JSON.parse(json);
    } catch {
      return;
    }
    if (!result || typeof result.requestId !== 'string') return;
    const waiter = pending.get(result.requestId);
    if (waiter) {
      pending.delete(result.requestId);
      waiter(result);
    }
  });
}

/**
 * Inject a queued message into the running turn. The reply settles the queue
 * row: 'steered' removes it from the queue, everything else keeps it queued.
 */
export function steerQueuedMessage(message: string): Promise<SteerResult> {
  ensureSubscription();
  return new Promise((resolve) => {
    const requestId = crypto.randomUUID();
    const timer = setTimeout(() => {
      pending.delete(requestId);
      resolve({ requestId, status: 'undelivered', reason: 'timeout' });
    }, STEER_TIMEOUT_MS);
    pending.set(requestId, (result) => {
      pending.delete(requestId);
      clearTimeout(timer);
      resolve({
        requestId: result.requestId,
        status: result.status === 'steered' ? 'steered'
          : result.status === 'rejected' ? 'rejected' : 'undelivered',
        reason: typeof result.reason === 'string' ? result.reason : '',
      });
    });
    sendAction(UPSTREAM.STEER_QUEUED_MESSAGE, JSON.stringify({ requestId, message }));
  });
}
