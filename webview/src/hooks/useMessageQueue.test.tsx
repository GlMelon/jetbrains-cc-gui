import { vi, beforeEach } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { useMessageQueue } from './useMessageQueue';
import type { QueuedMessageContext } from './useMessageQueue';

const onExecute = vi.fn();

beforeEach(() => {
  onExecute.mockClear();
});

function render(loading: boolean) {
  return renderHook(({ loading }: { loading: boolean }) =>
    useMessageQueue({ isLoading: loading, onExecute })
  , { initialProps: { loading } });
}

describe('useMessageQueue content context', () => {
  it('carries quote and file-reference snapshots on the queued item', () => {
    const { result } = render(true);
    const context: QueuedMessageContext = {
      quotes: { q1: 'quoted body' },
      fileReferences: { 'app.ts': '/one/app.ts' },
    };
    act(() => {
      result.current.enqueue('inspect @app.ts', undefined, context);
    });

    expect(result.current.queue).toHaveLength(1);
    expect(result.current.queue[0].quotes).toEqual({ q1: 'quoted body' });
    expect(result.current.queue[0].fileReferences).toEqual({ 'app.ts': '/one/app.ts' });
    expect(onExecute).not.toHaveBeenCalled();
  });

  it('hands the snapshot to onExecute when the queue idles', () => {
    const { result, rerender } = render(true);
    act(() => {
      result.current.enqueue('inspect @app.ts', undefined, {
        quotes: { q1: 'quoted body' },
        fileReferences: { 'app.ts': '/one/app.ts' },
      });
    });
    act(() => {
      rerender({ loading: false });
    });

    expect(onExecute).toHaveBeenCalledTimes(1);
    const [, , context] = onExecute.mock.calls[0];
    expect(context).toEqual({
      quotes: { q1: 'quoted body' },
      fileReferences: { 'app.ts': '/one/app.ts' },
    });
    expect(result.current.queue).toHaveLength(0);
  });

  it('passes no context for a plain queued message', () => {
    const { result, rerender } = render(true);
    act(() => {
      result.current.enqueue('plain text');
    });
    act(() => {
      rerender({ loading: false });
    });

    expect(onExecute).toHaveBeenCalledTimes(1);
    expect(onExecute.mock.calls[0][2]).toBeUndefined();
  });
});
