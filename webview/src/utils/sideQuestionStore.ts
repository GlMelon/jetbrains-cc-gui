/**
 * Side question (/btw) panel state.
 *
 * Kept outside the main messages state on purpose: side questions and their
 * answers never enter the conversation transcript or the main loading state.
 * Uses an external store so the bridge callback and the floating panel can
 * share it without prop drilling.
 *
 * Local semantics (one-shot CLI carrier): each ask runs in its own short-lived
 * process with no memory, so follow-ups are independent questions displayed as
 * separate panel turns — there is no daemon-side history to carry.
 */

import type { SideQuestionResult } from '../hooks/sideQuestionBridge';

export type SideQuestionTurnStatus = 'pending' | 'done' | 'error';

export interface SideQuestionTurn {
  id: string;
  requestId: string;
  question: string;
  answer: string | null;
  status: SideQuestionTurnStatus;
  code?: string;
}

export interface SideQuestionState {
  open: boolean;
  turns: SideQuestionTurn[];
}

let state: SideQuestionState = { open: false, turns: [] };
const listeners = new Set<() => void>();

function notify(): void {
  for (const listener of listeners) listener();
}

function setState(next: SideQuestionState): void {
  state = next;
  notify();
}

export function getSideQuestionState(): SideQuestionState {
  return state;
}

export function subscribeSideQuestion(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

let turnCounter = 0;

/** Open the panel (no-op when already open). */
export function openSideQuestion(): void {
  if (!state.open) setState({ ...state, open: true });
}

export function closeSideQuestion(): void {
  if (state.open || state.turns.length > 0) setState({ open: false, turns: [] });
}

/** Append a pending turn and return its requestId for the bridge call. */
export function startSideQuestionTurn(question: string, requestId: string): void {
  const turn: SideQuestionTurn = {
    id: `sq-${Date.now()}-${turnCounter++}`,
    requestId,
    question,
    answer: null,
    status: 'pending',
  };
  setState({ open: true, turns: [...state.turns, turn] });
}

/** Settle a turn from the backend reply; unknown requestIds are ignored. */
export function resolveSideQuestion(result: SideQuestionResult): void {
  const index = state.turns.findIndex(turn => turn.requestId === result.requestId);
  if (index === -1) return;
  const turns = state.turns.slice();
  turns[index] = result.status === 'ok'
    ? { ...turns[index], status: 'done', answer: result.answer ?? '' }
    : { ...turns[index], status: 'error', code: result.error ?? 'side_question_no_answer' };
  setState({ ...state, turns });
}

export function isSideQuestionPending(): boolean {
  return state.turns.some(turn => turn.status === 'pending');
}
