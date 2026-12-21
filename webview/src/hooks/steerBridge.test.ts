import { vi } from 'vitest';
import { steerQueuedMessage } from './steerBridge';
import { bridgeHub } from '../bridge';
import { DOWNSTREAM } from '../generated/protocol';

const sendActionMock = vi.fn();

vi.mock('../bridge/typed', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../bridge/typed')>();
  return { ...actual, sendAction: (...args: unknown[]) => sendActionMock(...(args as [])) };
});

it('settles a steer request from the matching requestId and removes the waiter', async () => {
  sendActionMock.mockClear();
  const pending = steerQueuedMessage('hello steer');
  const sent = JSON.parse(sendActionMock.mock.calls[0][1] as string) as {
    requestId: string;
    message: string;
  };
  expect(sent.message).toBe('hello steer');

  bridgeHub.dispatch(DOWNSTREAM.STEER_RESULT,
    JSON.stringify({ requestId: sent.requestId, status: 'steered', reason: 'folded' }));
  const result = await pending;
  expect(result.status).toBe('steered');
  expect(result.reason).toBe('folded');

  // A late duplicate reply for the same id must not resolve anything again.
  bridgeHub.dispatch(DOWNSTREAM.STEER_RESULT,
    JSON.stringify({ requestId: sent.requestId, status: 'undelivered', reason: 'late' }));
});

it('falls back to undelivered when the settlement never arrives', async () => {
  // Fake only the timer APIs: faking microtasks deadlocks runAllTimersAsync.
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  sendActionMock.mockClear();
  try {
    const pending = steerQueuedMessage('timeout case');
    await vi.runAllTimersAsync();
    const result = await pending;
    expect(result.status).toBe('undelivered');
    expect(result.reason).toBe('timeout');
    expect(vi.getTimerCount()).toBe(0);
  } finally {
    vi.useRealTimers();
  }
});
