import { describe, expect, it } from 'vitest';
import { clampPage, pageSequence } from './pagination';

describe('pageSequence', () => {
  it('shows every page when the total fits the compact pager', () => {
    expect(pageSequence(5, 2)).toEqual([1, 2, 3, 4, 5]);
    expect(pageSequence(7, 4)).toEqual([1, 2, 3, 4, 5, 6, 7]);
  });

  it('collapses distant pages into ellipsis gaps', () => {
    expect(pageSequence(14, 1)).toEqual([1, 2, '…', 14]);
    expect(pageSequence(14, 7)).toEqual([1, '…', 6, 7, 8, '…', 14]);
    expect(pageSequence(14, 14)).toEqual([1, '…', 13, 14]);
  });

  it('keeps neighbours on one side only near the edges', () => {
    expect(pageSequence(14, 2)).toEqual([1, 2, 3, '…', 14]);
    expect(pageSequence(14, 13)).toEqual([1, '…', 12, 13, 14]);
  });

  it('survives degenerate inputs', () => {
    expect(pageSequence(0, 3)).toEqual([1]);
    expect(pageSequence(14, 99)).toEqual([1, '…', 13, 14]);
    expect(pageSequence(14, -2)).toEqual([1, 2, '…', 14]);
  });
});

describe('clampPage', () => {
  it('clamps into the valid page range', () => {
    expect(clampPage(5, 14)).toBe(5);
    expect(clampPage(0, 14)).toBe(1);
    expect(clampPage(-3, 14)).toBe(1);
    expect(clampPage(99, 14)).toBe(14);
  });

  it('falls back to page 1 for non-finite input', () => {
    expect(clampPage(Number.NaN, 14)).toBe(1);
    expect(clampPage(Number.POSITIVE_INFINITY, 14)).toBe(1);
  });
});
