import { beforeEach, describe, expect, it } from 'vitest';
import {
  closeSideQuestion,
  getSideQuestionState,
  isSideQuestionPending,
  openSideQuestion,
  resolveSideQuestion,
  startSideQuestionTurn,
  subscribeSideQuestion,
} from './sideQuestionStore';

beforeEach(() => {
  closeSideQuestion();
});

describe('sideQuestionStore', () => {
  it('starts a pending turn and opens the panel', () => {
    startSideQuestionTurn('what about X', 'req-1');
    const state = getSideQuestionState();
    expect(state.open).toBe(true);
    expect(state.turns).toHaveLength(1);
    expect(state.turns[0]).toMatchObject({ requestId: 'req-1', question: 'what about X', status: 'pending' });
    expect(isSideQuestionPending()).toBe(true);
  });

  it('settles a turn by requestId and ignores unknown ones', () => {
    startSideQuestionTurn('q', 'req-1');
    resolveSideQuestion({ requestId: 'unknown', status: 'ok', answer: 'nope' });
    expect(getSideQuestionState().turns[0].status).toBe('pending');

    resolveSideQuestion({ requestId: 'req-1', status: 'ok', answer: 'an answer' });
    const turn = getSideQuestionState().turns[0];
    expect(turn.status).toBe('done');
    expect(turn.answer).toBe('an answer');
    expect(isSideQuestionPending()).toBe(false);
  });

  it('settles errors with their backend code', () => {
    startSideQuestionTurn('q', 'req-1');
    resolveSideQuestion({ requestId: 'req-1', status: 'error', error: 'side_question_timeout' });
    const turn = getSideQuestionState().turns[0];
    expect(turn.status).toBe('error');
    expect(turn.code).toBe('side_question_timeout');
  });

  it('close clears turns and open after close starts fresh', () => {
    startSideQuestionTurn('q', 'req-1');
    closeSideQuestion();
    expect(getSideQuestionState()).toEqual({ open: false, turns: [] });
    openSideQuestion();
    expect(getSideQuestionState()).toEqual({ open: true, turns: [] });
  });

  it('notifies subscribers on every transition', () => {
    let notifications = 0;
    const unsubscribe = subscribeSideQuestion(() => { notifications += 1; });
    startSideQuestionTurn('q', 'req-1');
    resolveSideQuestion({ requestId: 'req-1', status: 'ok', answer: 'a' });
    closeSideQuestion();
    unsubscribe();
    closeSideQuestion();
    expect(notifications).toBe(3);
  });
});
