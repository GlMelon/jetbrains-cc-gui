import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { sendAction } from '../../../bridge/typed';
import { UPSTREAM } from '../../../generated/protocol';
import GeminiIdleReapCard from './index';

const LABELS: Record<string, string> = {
  'settings.gemini.idleReapLabel': 'Idle reap window (minutes)',
  'settings.gemini.idleReapHelp': 'Idle reap help',
  'settings.gemini.idleReapDisabled': 'Disabled',
};

vi.mock('react-i18next', () => ({
  // import 链(src/i18n/config.ts)需要该导出;mock 环境不真正初始化。
  initReactI18next: { type: '3rdParty', init: () => {} },
  useTranslation: () => ({
    t: (key: string, options?: { defaultValue?: string }) => LABELS[key] ?? options?.defaultValue ?? key,
    i18n: { exists: (key: string) => key in LABELS },
  }),
}));

type Echo = (payload: string) => void;
let echo: Echo | undefined;

vi.mock('../../../bridge/typed', () => ({
  sendAction: vi.fn(),
  subscribeEvent: vi.fn((_event: unknown, listener: Echo) => {
    echo = listener;
    return vi.fn();
  }),
}));

/** 模拟后端推送权威值(已钳制)的 SETTING_GEMINI_IDLE_REAP_MINUTES 回显。 */
const pushEcho = (minutes: number) => {
  act(() => echo?.(JSON.stringify({ geminiIdleReapMinutes: minutes })));
};

const input = () => screen.getByLabelText('Idle reap window (minutes)') as HTMLInputElement;

const setCalls = () => vi.mocked(sendAction).mock.calls.filter(([action]) => action === UPSTREAM.SET_GEMINI_IDLE_REAP_MINUTES);

describe('GeminiIdleReapCard', () => {
  beforeEach(() => {
    cleanup();
    echo = undefined;
    vi.mocked(sendAction).mockClear();
  });

  it('asks for the current value on mount and stays disabled until the backend answers', () => {
    render(<GeminiIdleReapCard />);

    expect(sendAction).toHaveBeenCalledWith(UPSTREAM.GET_GEMINI_IDLE_REAP_MINUTES);
    expect(input().disabled).toBe(true);

    pushEcho(30);
    expect(input().disabled).toBe(false);
    expect(input().value).toBe('30');
  });

  it('hands the draft to the backend untouched and follows the clamped echo', () => {
    render(<GeminiIdleReapCard />);
    pushEcho(30);

    fireEvent.change(input(), { target: { value: '45.9' } });
    fireEvent.blur(input());
    expect(setCalls()).toEqual([[UPSTREAM.SET_GEMINI_IDLE_REAP_MINUTES, { geminiIdleReapMinutes: 45.9 }]]);
    // 后端回显到达前,前端不自行取整或钳制。
    expect(input().value).toBe('45.9');

    pushEcho(45);
    expect(input().value).toBe('45');
  });

  it('sends an out-of-range draft as typed instead of clamping it locally', () => {
    render(<GeminiIdleReapCard />);
    pushEcho(30);

    fireEvent.change(input(), { target: { value: '99000' } });
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(setCalls()).toEqual([[UPSTREAM.SET_GEMINI_IDLE_REAP_MINUTES, { geminiIdleReapMinutes: 99000 }]]);
    expect(input().hasAttribute('max')).toBe(false);

    pushEcho(1440);
    expect(input().value).toBe('1440');
  });

  it('restores the authoritative value on a blank draft and sends nothing', () => {
    render(<GeminiIdleReapCard />);
    pushEcho(0); // 看门狗已关闭

    fireEvent.change(input(), { target: { value: '' } });
    fireEvent.blur(input());

    expect(setCalls()).toEqual([]);
    expect(input().value).toBe('0'); // 绝不把已关闭的看门狗翻回默认值
  });

  it('reverts the draft on Escape', () => {
    render(<GeminiIdleReapCard />);
    pushEcho(30);

    fireEvent.change(input(), { target: { value: '77' } });
    fireEvent.keyDown(input(), { key: 'Escape' });

    expect(input().value).toBe('30');
    expect(setCalls()).toEqual([]);
  });

  it('ignores echoes that carry no usable number', () => {
    render(<GeminiIdleReapCard />);

    act(() => echo?.(JSON.stringify({ geminiIdleReapMinutes: 'abc' })));
    expect(input().disabled).toBe(true);

    pushEcho(12);
    expect(input().value).toBe('12');
  });
});
