import { describe, expect, it } from 'vitest';
import {
  MAX_GEMINI_IDLE_REAP_MINUTES,
  MIN_GEMINI_IDLE_REAP_MINUTES,
  clampGeminiIdleReapMinutes,
} from './geminiIdleReap';

describe('clampGeminiIdleReapMinutes', () => {
  it('yields null for blank, non-numeric and non-finite drafts (no commit)', () => {
    expect(clampGeminiIdleReapMinutes('')).toBeNull();
    expect(clampGeminiIdleReapMinutes('   ')).toBeNull();
    expect(clampGeminiIdleReapMinutes('abc')).toBeNull();
    expect(clampGeminiIdleReapMinutes(Number.NaN)).toBeNull();
    expect(clampGeminiIdleReapMinutes(Infinity)).toBeNull();
  });

  it('rounds positive fractions up to one so a draft never silently disables', () => {
    expect(clampGeminiIdleReapMinutes(0.5)).toBe(1);
    expect(clampGeminiIdleReapMinutes('0.2')).toBe(1);
  });

  it('clamps negatives and zero to zero (disabled, matching the Java setter)', () => {
    expect(clampGeminiIdleReapMinutes(-3)).toBe(0);
    expect(clampGeminiIdleReapMinutes('0')).toBe(0);
    expect(clampGeminiIdleReapMinutes(-0.9)).toBe(0);
  });

  it('truncates whole-minute drafts inside the window', () => {
    expect(clampGeminiIdleReapMinutes(30)).toBe(30);
    expect(clampGeminiIdleReapMinutes('45.9')).toBe(45);
  });

  it('caps at the 24h bound (32-bit timer overflow guard in the bridge)', () => {
    expect(clampGeminiIdleReapMinutes(MAX_GEMINI_IDLE_REAP_MINUTES)).toBe(1440);
    expect(clampGeminiIdleReapMinutes(99_999)).toBe(1440);
    expect(MIN_GEMINI_IDLE_REAP_MINUTES).toBe(0);
  });
});
