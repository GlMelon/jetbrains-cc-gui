import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { useTranslation } from 'react-i18next';
import { Check, Copy, Send, X } from 'lucide-react';
import MarkdownBlock from './MarkdownBlock';
import {
  closeSideQuestion,
  getSideQuestionState,
  isSideQuestionPending,
  startSideQuestionTurn,
  subscribeSideQuestion,
  type SideQuestionTurn,
} from '../utils/sideQuestionStore';
import { askSideQuestion } from '../hooks/sideQuestionBridge';
import { copyToClipboard } from '../utils/copyUtils';

/**
 * Floating /btw side-question panel. Answers live only inside this panel and
 * are never appended to the main conversation. Local carrier runs each ask in
 * its own one-shot CLI process, so follow-ups are independent questions.
 */
const SideQuestionPanel = () => {
  const { t } = useTranslation();
  const state = useSyncExternalStore(subscribeSideQuestion, getSideQuestionState, getSideQuestionState);
  const [draft, setDraft] = useState('');
  const [copiedTurnId, setCopiedTurnId] = useState<string | null>(null);
  const bodyRef = useRef<HTMLDivElement>(null);
  const pending = isSideQuestionPending();

  useEffect(() => {
    if (bodyRef.current) {
      bodyRef.current.scrollTop = bodyRef.current.scrollHeight;
    }
  }, [state.turns]);

  if (!state.open) return null;

  const submit = () => {
    const question = draft.trim();
    if (!question || pending) return;
    setDraft('');
    startSideQuestionTurn(question, askSideQuestion(question));
  };

  const copyAnswer = async (turn: SideQuestionTurn) => {
    if (!turn.answer) return;
    await copyToClipboard(turn.answer);
    setCopiedTurnId(turn.id);
    setTimeout(() => {
      setCopiedTurnId(current => (current === turn.id ? null : current));
    }, 1500);
  };

  return (
    <div className="side-question-panel" role="dialog" aria-label={t('sideQuestion.title')}>
      <div className="side-question-header">
        <span className="side-question-title">{t('sideQuestion.title')}</span>
        <button
          type="button"
          className="side-question-close"
          aria-label={t('sideQuestion.close')}
          title={t('sideQuestion.close')}
          onClick={() => closeSideQuestion()}
        >
          <X size={14} />
        </button>
      </div>
      <div className="side-question-body" ref={bodyRef}>
        {state.turns.length === 0 && (
          <div className="side-question-empty">{t('sideQuestion.empty')}</div>
        )}
        {state.turns.map(turn => (
          <div key={turn.id} className="side-question-turn">
            <div className="side-question-question">{turn.question}</div>
            {turn.status === 'pending' && (
              <div className="side-question-status">{t('sideQuestion.pending')}</div>
            )}
            {turn.status === 'error' && (
              <div className="side-question-status error">
                {t(`sideQuestion.${errorCodeKey(turn.code)}`)}
              </div>
            )}
            {turn.status === 'done' && (
              <div className="side-question-answer">
                <MarkdownBlock content={turn.answer ?? ''} />
                <button
                  type="button"
                  className="side-question-copy"
                  aria-label={t('sideQuestion.copy')}
                  title={t('sideQuestion.copy')}
                  onClick={() => { void copyAnswer(turn); }}
                >
                  {copiedTurnId === turn.id ? <Check size={12} /> : <Copy size={12} />}
                </button>
              </div>
            )}
          </div>
        ))}
      </div>
      <div className="side-question-input-row">
        <input
          type="text"
          className="side-question-input"
          placeholder={t('sideQuestion.placeholder')}
          value={draft}
          disabled={pending}
          onChange={event => setDraft(event.target.value)}
          onKeyDown={event => {
            if (event.key === 'Enter') {
              event.preventDefault();
              submit();
            }
          }}
        />
        <button
          type="button"
          className="side-question-send"
          aria-label={t('sideQuestion.send')}
          title={t('sideQuestion.send')}
          disabled={pending || !draft.trim()}
          onClick={submit}
        >
          <Send size={13} />
        </button>
      </div>
    </div>
  );
};

/** Map a backend/bridge error code to an i18n suffix (fallback: failed). */
function errorCodeKey(code?: string): string {
  const known = ['stale', 'busy', 'modelFailed', 'timeout', 'unsupported', 'noAnswer'];
  const map: Record<string, string> = {
    side_question_empty: 'empty',
    side_question_unsupported: 'unsupported',
    side_question_timeout: 'timeout',
    side_question_model_failed: 'modelFailed',
    side_question_cancelled: 'failed',
    side_question_no_session: 'stale',
    side_question_no_answer: 'noAnswer',
  };
  const mapped = code ? map[code] : undefined;
  return mapped && known.includes(mapped) ? mapped : 'failed';
}

export default SideQuestionPanel;
