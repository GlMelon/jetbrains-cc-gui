import { describe, expect, it } from 'vitest';
import { parseGeminiIdleReapDraft } from './geminiIdleReap';

describe('parseGeminiIdleReapDraft', () => {
  it('yields null for blank, non-numeric and non-finite drafts (no commit)', () => {
    expect(parseGeminiIdleReapDraft('')).toBeNull();
    expect(parseGeminiIdleReapDraft('   ')).toBeNull();
    expect(parseGeminiIdleReapDraft('abc')).toBeNull();
    expect(parseGeminiIdleReapDraft(Number.NaN)).toBeNull();
    expect(parseGeminiIdleReapDraft(Infinity)).toBeNull();
    expect(parseGeminiIdleReapDraft(undefined)).toBeNull();
    expect(parseGeminiIdleReapDraft(null)).toBeNull();
  });

  it('passes numeric drafts through untouched — clamping belongs to the backend', () => {
    // 范围钳制([0, 1440])与取整只在后端(CodemossSettingsService.clampGeminiIdleReapMinutes),
    // 前端原样提交并按回显刷新,避免两端各写一份规则而漂移。
    expect(parseGeminiIdleReapDraft(30)).toBe(30);
    expect(parseGeminiIdleReapDraft('45.9')).toBe(45.9);
    expect(parseGeminiIdleReapDraft('0.5')).toBe(0.5);
    expect(parseGeminiIdleReapDraft(-3)).toBe(-3);
    expect(parseGeminiIdleReapDraft(99_999)).toBe(99_999);
  });
});
