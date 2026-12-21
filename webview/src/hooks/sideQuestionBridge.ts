import { sendAction, subscribeEvent } from '../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../generated/protocol';
import { resolveSideQuestion } from '../utils/sideQuestionStore';

/**
 * /btw 侧问 typed 通道:上行 ask_side_question / cancel_side_question,
 * 下行 side_question.result(requestId 匹配)。后端承诺所有失败路径必答
 * error;本桥仅保留一个宽于后端 TIMEOUT_MS 的超时兜底(桥级故障时置失败,
 * 防面板永久 pending)。
 */

export interface SideQuestionResult {
  requestId: string;
  status: 'ok' | 'error';
  answer?: string;
  error?: string;
}

const SIDE_QUESTION_TIMEOUT_MS = 165_000; // 后端 TIMEOUT_MS(150s)+ 余量

let subscribed = false;
const timers = new Map<string, ReturnType<typeof setTimeout>>();

function ensureSubscription() {
  if (subscribed) return;
  subscribed = true;
  subscribeEvent<string>(DOWNSTREAM.SIDE_QUESTION_RESULT, (json) => {
    let result: SideQuestionResult;
    try {
      result = JSON.parse(json);
    } catch {
      return;
    }
    if (!result || typeof result.requestId !== 'string') return;
    const timer = timers.get(result.requestId);
    if (timer) {
      clearTimeout(timer);
      timers.delete(result.requestId);
    }
    resolveSideQuestion({
      requestId: result.requestId,
      status: result.status === 'ok' ? 'ok' : 'error',
      answer: typeof result.answer === 'string' ? result.answer : undefined,
      error: typeof result.error === 'string' ? result.error : undefined,
    });
  });
}

/** Ask a side question; the panel turn settles from the backend reply or the timeout. */
export function askSideQuestion(question: string): string {
  ensureSubscription();
  const requestId = crypto.randomUUID();
  const timer = setTimeout(() => {
    timers.delete(requestId);
    resolveSideQuestion({ requestId, status: 'error', error: 'side_question_timeout' });
  }, SIDE_QUESTION_TIMEOUT_MS);
  timers.set(requestId, timer);
  sendAction(UPSTREAM.ASK_SIDE_QUESTION, JSON.stringify({ requestId, question }));
  return requestId;
}

/** Cancel a pending side question; the backend kills the CLI process tree. */
export function cancelSideQuestion(requestId: string): void {
  const timer = timers.get(requestId);
  if (timer) {
    clearTimeout(timer);
    timers.delete(requestId);
  }
  sendAction(UPSTREAM.CANCEL_SIDE_QUESTION, JSON.stringify({ requestId }));
}
