import { beforeEach, vi } from 'vitest';
import { askSideQuestion } from './sideQuestionBridge';
import { bridgeHub } from '../bridge';
import { DOWNSTREAM } from '../generated/protocol';
import { closeSideQuestion, getSideQuestionState, startSideQuestionTurn } from '../utils/sideQuestionStore';

const sendActionMock = vi.fn();

vi.mock('../bridge/typed', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../bridge/typed')>();
  return { ...actual, sendAction: (...args: unknown[]) => sendActionMock(...(args as [])) };
});

beforeEach(() => {
  sendActionMock.mockClear();
  closeSideQuestion();
});

describe('sideQuestionBridge', () => {
  it('sends the requestId/question pair and settles the panel turn from the reply', () => {
    const requestId = askSideQuestion('what about X');
    startSideQuestionTurn('what about X', requestId);

    expect(sendActionMock).toHaveBeenCalledTimes(1);
    const [action, payload] = sendActionMock.mock.calls[0];
    expect(action).toBe('ask_side_question');
    expect(JSON.parse(payload as string)).toEqual({ requestId, question: 'what about X' });

    bridgeHub.dispatch(DOWNSTREAM.SIDE_QUESTION_RESULT,
      JSON.stringify({ requestId, status: 'ok', answer: 'the answer' }));
    const turn = getSideQuestionState().turns.at(-1);
    expect(turn?.status).toBe('done');
    expect(turn?.answer).toBe('the answer');
  });

  it('drops replies for unknown requestIds', () => {
    startSideQuestionTurn('q', 'local-req');
    bridgeHub.dispatch(DOWNSTREAM.SIDE_QUESTION_RESULT,
      JSON.stringify({ requestId: 'other', status: 'ok', answer: 'nope' }));
    expect(getSideQuestionState().turns[0].status).toBe('pending');
  });

  it('maps error replies onto the panel turn code', () => {
    const requestId = askSideQuestion('q');
    startSideQuestionTurn('q', requestId);
    bridgeHub.dispatch(DOWNSTREAM.SIDE_QUESTION_RESULT,
      JSON.stringify({ requestId, status: 'error', error: 'side_question_unsupported' }));
    const turn = getSideQuestionState().turns.at(-1);
    expect(turn?.status).toBe('error');
    expect(turn?.code).toBe('side_question_unsupported');
  });
});
