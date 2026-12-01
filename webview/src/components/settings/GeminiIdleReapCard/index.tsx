import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { sendAction, subscribeEvent } from '../../../bridge/typed';
import { UPSTREAM, DOWNSTREAM } from '../../../generated/protocol';
import { MAX_GEMINI_IDLE_REAP_MINUTES, MIN_GEMINI_IDLE_REAP_MINUTES, clampGeminiIdleReapMinutes } from '../../../utils/geminiIdleReap';
import styles from '../GeminiProviderSection/style.module.less';

/**
 * Gemini(Antigravity agy)空闲收割静默窗口设置卡(挂 Antigravity 设置面板)。
 *
 * 对话链路(本地 typed 协议,上游 4913f3a5e 字符串派发按总则二/三 typed 化):
 *   sendAction(GET_GEMINI_IDLE_REAP_MINUTES)  → SETTING_GEMINI_IDLE_REAP_MINUTES 下行 {"geminiIdleReapMinutes": <int>}
 *   sendAction(SET_GEMINI_IDLE_REAP_MINUTES)  → 同一下行事件回显
 *
 * 语义:stdout 静默超过 N 分钟的 Gemini 回合被 ai-bridge 看门狗收割;0 = 关闭。
 * 提交时机 = blur / Enter(绝不逐键持久化:输入 30→45 的中间态 "4" 不得落盘),
 * draft 在提交时 clamp 到 [0,1440];Escape 回退到最近权威值,空白/非法草稿
 * 恢复权威值且不发送 —— 绝不把已关闭(0)的看门狗静默翻回默认值。
 */

interface IdleReapPayload {
  geminiIdleReapMinutes?: number;
}

const parseMinutes = (payload: unknown): number | null => {
  let parsed: IdleReapPayload | null = null;
  if (typeof payload === 'string') {
    try {
      parsed = JSON.parse(payload) as IdleReapPayload;
    } catch {
      return null;
    }
  } else if (payload && typeof payload === 'object') {
    parsed = payload as IdleReapPayload;
  }
  const value = parsed?.geminiIdleReapMinutes;
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) {
    return null;
  }
  return Math.floor(value);
};

const GeminiIdleReapCard = () => {
  const { t } = useTranslation();
  // null = Java 尚未应答(输入保持禁用)
  const [minutes, setMinutes] = useState<number | null>(null);
  // 输入框显示值;仅 commit() 将其落盘。
  const [draft, setDraft] = useState('');
  const label = t('settings.gemini.idleReapLabel');

  useEffect(() => {
    const unsubscribe = subscribeEvent<string>(DOWNSTREAM.SETTING_GEMINI_IDLE_REAP_MINUTES, (payload) => {
      const parsed = parseMinutes(payload);
      if (parsed !== null) {
        setMinutes(parsed);
        setDraft(String(parsed));
      }
    });
    sendAction(UPSTREAM.GET_GEMINI_IDLE_REAP_MINUTES);
    return unsubscribe;
  }, []);

  const commit = useCallback(() => {
    if (minutes === null) return;
    const clamped = clampGeminiIdleReapMinutes(draft);
    if (clamped === null) {
      // 空白/非法草稿(放弃或清空的编辑):回显权威值 —— 不提交,也绝不把已关闭的看门狗翻回默认。
      setDraft(String(minutes));
      return;
    }
    setDraft(String(clamped));
    if (clamped !== minutes) {
      setMinutes(clamped);
      sendAction(UPSTREAM.SET_GEMINI_IDLE_REAP_MINUTES, { geminiIdleReapMinutes: clamped });
    }
  }, [draft, minutes]);

  const revert = useCallback(() => {
    if (minutes !== null) {
      setDraft(String(minutes));
    }
  }, [minutes]);

  return (
    <div className={styles.cliInfoCard} data-testid="gemini-idle-reap-card">
      <div className={styles.cliInfoIcon}>
        <span className="codicon codicon-watch" aria-hidden="true" />
      </div>
      <div className={styles.cliInfoContent}>
        <div className={styles.cliInfoTitle} title={label}>{label}</div>
        <div className={styles.cliInfoDesc} title={t('settings.gemini.idleReapHelp')}>
          {t('settings.gemini.idleReapHelp')}
        </div>
        <div style={{ marginTop: 8, display: 'flex', gap: 8, alignItems: 'center' }}>
          {minutes === 0 && <span>{t('settings.gemini.idleReapDisabled')}</span>}
          <input
            type="number"
            min={MIN_GEMINI_IDLE_REAP_MINUTES}
            max={MAX_GEMINI_IDLE_REAP_MINUTES}
            step={1}
            value={draft}
            disabled={minutes === null}
            aria-label={label}
            title={t('settings.gemini.idleReapHelp')}
            onChange={(e) => setDraft(e.target.value)}
            onBlur={commit}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                commit();
              } else if (e.key === 'Escape') {
                e.preventDefault();
                revert();
              }
            }}
          />
        </div>
      </div>
    </div>
  );
};

export default GeminiIdleReapCard;
