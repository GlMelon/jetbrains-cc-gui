import { vi } from 'vitest';
import { queueRecoveryRequest } from './queueRecoveryBridge';
import { bridgeHub } from '../bridge';
import { DOWNSTREAM } from '../generated/protocol';

const sendActionMock = vi.fn();

vi.mock('../bridge/typed', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../bridge/typed')>();
  return { ...actual, sendAction: (...args: unknown[]) => sendActionMock(...(args as [])) };
});

it.each([
  ['restore', 'QUEUE_RESTORE_UNCONFIRMED'],
  ['retryItem', 'QUEUE_RESTORE_UNCONFIRMED'],
  ['putAttachment', 'QUEUE_BACKUP_TIMEOUT'],
  ['discard', 'QUEUE_BACKUP_TIMEOUT'],
])('distinguishes a missing %s reply from a definite rejection', async (action, expected) => {
  // Fake only the timer APIs: faking microtasks deadlocks runAllTimersAsync.
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  sendActionMock.mockClear();
  try {
    const request = { action, provider: 'claude', sessionId: 'test' };
    const timeout = expect(queueRecoveryRequest(request)).rejects.toThrow(expected);
    await vi.runAllTimersAsync();
    await timeout;

    const rejected = queueRecoveryRequest(request);
    // calls[0] is the timed-out first request; the live one is calls[1].
    const sent = JSON.parse(sendActionMock.mock.calls[1][1] as string) as { requestId: string };
    bridgeHub.dispatch(DOWNSTREAM.QUEUE_RECOVERY_RESPONSE,
      JSON.stringify({ requestId: sent.requestId, ok: false, error: 'QUEUE_QUOTA_EXCEEDED' }));
    await expect(rejected).rejects.toThrow('QUEUE_QUOTA_EXCEEDED');
    expect(vi.getTimerCount()).toBe(0);
  } finally {
    vi.useRealTimers();
  }
});
