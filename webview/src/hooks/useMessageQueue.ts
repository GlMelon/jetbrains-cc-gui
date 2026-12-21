import { useState, useCallback, useEffect, useRef } from 'react';
import type { Attachment } from '../components/ChatInputBox/types';
import type { QuoteSnapshot } from '../components/ChatInputBox/utils/quoteRegistry';
import { useQueueRecovery } from './useQueueRecovery';
import type { QueueRecoveryScope } from './useQueueRecovery';
import type { QueueBackup, QueueRecoveryReply } from './queueRecoveryBridge';

export interface QueuedMessage {
  id: string;
  content: string;
  attachments?: Attachment[];
  /**
   * Text behind the quote chips in `content`. The input prunes quotes it no
   * longer shows, so a queued message keeps its own copy for send, edit and
   * steer — otherwise a pruned or restarted-away registry silently drops the
   * quoted text when the token is expanded.
   */
  quotes?: QuoteSnapshot;
  /** displayPath → absolutePath for the file chips referenced by `content`. */
  fileReferences?: Record<string, string>;
  queuedAt: number;
}

/** Content context a queued message carries into dispatch (vs. a direct send). */
export interface QueuedMessageContext {
  quotes?: QuoteSnapshot;
  fileReferences?: Record<string, string>;
}

export interface UseMessageQueueOptions {
  /** Whether AI is currently processing */
  isLoading: boolean;
  /** Callback to execute a message */
  onExecute: (content: string, attachments?: Attachment[], context?: QueuedMessageContext) => void;
  /** Host-backed queue backup scope; omit to run without recovery */
  recoveryScope?: QueueRecoveryScope;
}

export interface QueueRecoveryState {
  status: 'saving' | 'saved' | 'error' | 'unbound';
  candidates: QueueBackup[];
  busy: boolean;
  writeFailed: boolean;
  unconfirmed?: boolean;
  retry: () => void;
  restore: (owner?: string, itemId?: string) => Promise<QueueRecoveryReply>;
  discard: (owner?: string, itemId?: string) => Promise<void>;
}

export interface UseMessageQueueReturn {
  /** Current queue */
  queue: QueuedMessage[];
  /** Add message to queue */
  enqueue: (content: string, attachments?: Attachment[], context?: QueuedMessageContext) => void;
  /** Remove message from queue by id */
  dequeue: (id: string) => void;
  /** Clear entire queue */
  clearQueue: () => void;
  /** Reorder queue by an ordered list of ids (index 0 executes first) */
  reorder: (orderedIds: string[]) => void;
  /** Whether queue has items */
  hasQueuedMessages: boolean;
  /** Host-backed backup state and recovery actions */
  recovery: QueueRecoveryState;
}

/**
 * Hook for managing message queue
 * Automatically executes next message when loading completes
 */
export function useMessageQueue({
  isLoading,
  onExecute,
  recoveryScope,
}: UseMessageQueueOptions): UseMessageQueueReturn {
  const [queue, setQueue] = useState<QueuedMessage[]>([]);
  const backend = useQueueRecovery(recoveryScope);
  const { enabled: recoveryEnabled, ready: recoveryReady, status: recoveryStatus,
    generation: recoveryGeneration, request: recoveryRequest } = backend;

  // Generate unique ID
  const generateId = useCallback(() => {
    return `queue-${Date.now()}-${Math.random().toString(36).substr(2, 9)}`;
  }, []);

  // Add message to queue
  const enqueue = useCallback((content: string, attachments?: Attachment[], context?: QueuedMessageContext) => {
    const newItem: QueuedMessage = {
      id: generateId(),
      content,
      attachments,
      queuedAt: Date.now(),
      ...(context?.quotes ? { quotes: context.quotes } : {}),
      ...(context?.fileReferences ? { fileReferences: context.fileReferences } : {}),
    };
    setQueue(prev => [...prev, newItem]);
  }, [generateId]);

  // Remove message from queue
  const dequeue = useCallback((id: string) => {
    setQueue(prev => prev.filter(item => item.id !== id));
  }, []);

  // Clear entire queue
  const clearQueue = useCallback(() => {
    setQueue([]);
  }, []);

  /**
   * Reorder the queue by the given id sequence (orderedIds[0] executes next).
   * - Ids not present in the current queue are ignored.
   * - Items missing from orderedIds (e.g. enqueued mid-drag) are appended in
   *   their original order so no message is ever dropped.
   */
  const reorder = useCallback((orderedIds: string[]) => {
    setQueue(prev => {
      const byId = new Map(prev.map(item => [item.id, item]));
      const seen = new Set<string>();
      const ordered: QueuedMessage[] = [];
      for (const id of orderedIds) {
        const item = byId.get(id);
        if (item && !seen.has(id)) {
          ordered.push(item);
          seen.add(id);
        }
      }
      const remaining = prev.filter(item => !seen.has(item.id));
      return [...ordered, ...remaining];
    });
  }, []);

  // ── Host-backed queue backup ──
  // Every committed queue state is snapshotted (revision fencing lives in the
  // backend chain); dispatch marks the row so a closed IDE cannot re-queue it.
  const save = useCallback((items: QueuedMessage[]) => {
    if (!recoveryEnabled || !recoveryReady) return;
    void recoveryRequest('write', items).catch(() => {});
  }, [recoveryEnabled, recoveryReady, recoveryRequest]);

  const prevSavedQueueRef = useRef<QueuedMessage[] | null>(null);
  useEffect(() => {
    if (!recoveryEnabled || recoveryScope?.transitioning) return;
    if (prevSavedQueueRef.current === queue) return;
    prevSavedQueueRef.current = queue;
    save(queue);
  }, [queue, save, recoveryEnabled, recoveryScope?.transitioning]);

  const restore = useCallback(async (owner?: string, itemId?: string) => {
    const reply = await recoveryRequest('restore', queue, owner ? [owner] : undefined, itemId);
    const items = reply.items ?? [];
    if (items.length > 0) {
      setQueue(prev => [...prev, ...items]);
    }
    return reply;
  }, [recoveryRequest, queue]);

  const discard = useCallback(async (owner?: string, itemId?: string) => {
    await recoveryRequest('discard', undefined, owner ? [owner] : undefined, itemId);
  }, [recoveryRequest]);

  const recovery: QueueRecoveryState = {
    status: recoveryEnabled ? recoveryStatus : 'unbound',
    candidates: backend.candidates,
    busy: recoveryStatus === 'saving',
    writeFailed: backend.writeFailed,
    unconfirmed: false,
    retry: backend.retry,
    restore,
    discard,
  };

  // Auto-execute next message whenever the chat is idle. Dequeue and execute
  // must stay atomic inside this effect: deferring the execution behind a
  // timer let the very next re-render (the dequeue's own state update) run
  // effect cleanup, cancel the timer, and silently drop the already-dequeued
  // message. Checking "idle && non-empty" instead of a loading transition also
  // covers messages enqueued while `isLoading` was already flipping to false.
  // With recovery enabled, dispatch waits for the backup binding so the first
  // send is always backed up; a failed backend degrades to dispatch-only.
  useEffect(() => {
    if (isLoading || queue.length === 0) {
      return;
    }
    if (recoveryEnabled && !recoveryReady && recoveryStatus !== 'error') {
      return;
    }
    const nextMessage = queue[0];
    setQueue(prev => prev.slice(1));
    if (recoveryEnabled && recoveryReady) {
      void recoveryRequest('markDispatch', undefined, undefined, nextMessage.id).catch(() => {});
    }
    onExecute(nextMessage.content, nextMessage.attachments,
      nextMessage.quotes || nextMessage.fileReferences
        ? { quotes: nextMessage.quotes, fileReferences: nextMessage.fileReferences }
        : undefined);
  }, [isLoading, queue, onExecute, recoveryEnabled, recoveryReady, recoveryStatus,
    recoveryGeneration, recoveryRequest]);

  return {
    queue,
    enqueue,
    dequeue,
    clearQueue,
    reorder,
    hasQueuedMessages: queue.length > 0,
    recovery,
  };
}
