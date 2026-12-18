import { sendAction } from '../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../generated/protocol';
import { subscribeEvent } from '../bridge/typed';
import type { QueuedMessage } from './useMessageQueue';
import type { Attachment } from '../components/ChatInputBox/types';

export interface QueueBackup {
  owner: string;
  revision: number;
  items: (QueuedMessage & { dispatching?: boolean; verifyPending?: boolean; error?: string })[];
}

export interface QueueRecoveryReply {
  owner?: string;
  candidates?: QueueBackup[];
  items?: QueuedMessage[];
  revision?: number;
  blobHash?: string;
}

interface Request {
  action: string;
  provider: string;
  sessionId: string | null;
  owner?: string;
  revision?: number;
  items?: unknown[];
  sourceOwners?: string[];
  requestedIds?: string[];
  itemId?: string;
  attachment?: Attachment;
}

// Ordinary sends wait on these two operations. Large uploads and restores can take longer.
const DISPATCH_TIMEOUT_MS = 1000;
const BACKUP_TIMEOUT_MS = 30000;

/** Pending requests keyed by id; the bridge event dispatches to the waiter. */
const pending = new Map<string, (reply: QueueRecoveryReply & { ok?: boolean; error?: string }) => void>();

let subscribed = false;
function ensureSubscription() {
  if (subscribed) return;
  subscribed = true;
  subscribeEvent<string>(DOWNSTREAM.QUEUE_RECOVERY_RESPONSE, (json) => {
    let reply: QueueRecoveryReply & { requestId?: string; ok?: boolean; error?: string };
    try {
      reply = JSON.parse(json);
    } catch {
      return;
    }
    const waiter = reply.requestId ? pending.get(reply.requestId) : undefined;
    if (waiter) {
      pending.delete(reply.requestId as string);
      waiter(reply);
    }
  });
}

/** Each request carries its id; late replies belong only to its originating page. */
export function queueRecoveryRequest(request: Request): Promise<QueueRecoveryReply> {
  ensureSubscription();
  return new Promise((resolve, reject) => {
    const requestId = crypto.randomUUID();
    const finish = (error?: string, reply?: QueueRecoveryReply) => {
      pending.delete(requestId);
      clearTimeout(timer);
      if (error) reject(new Error(error));
      else resolve(reply ?? {});
    };
    const receive = (reply: QueueRecoveryReply & { ok?: boolean; error?: string }) => {
      if (!reply || typeof reply !== 'object') return;
      finish(reply.ok ? undefined : reply.error ?? 'QUEUE_BACKUP_FAILED', reply);
    };
    const timeout = request.action === 'bind' || request.action === 'markDispatch'
      ? DISPATCH_TIMEOUT_MS : BACKUP_TIMEOUT_MS;
    const canConsumeBackup = request.action === 'restore' || request.action === 'retryItem';
    const timer = setTimeout(() => finish(canConsumeBackup ? 'QUEUE_RESTORE_UNCONFIRMED' : 'QUEUE_BACKUP_TIMEOUT'), timeout);
    pending.set(requestId, receive);
    sendAction(UPSTREAM.QUEUE_RECOVERY, JSON.stringify({ ...request, requestId }));
  });
}
