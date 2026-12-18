import { describe, expect, it } from 'vitest';
import { mergeHistoryPage } from './historyPageCallbacks';
import type { HistoryData } from '../../../types';

const row = (sessionId: string) => ({ sessionId, title: sessionId, lastTimestamp: '2026-01-01T00:00:00Z' });

describe('mergeHistoryPage', () => {
  it('replaces the whole list on the first page and carries metadata', () => {
    const prev: HistoryData = {
      success: true,
      sessions: [row('stale')],
      favorites: { old: { favoritedAt: 1 } },
    };
    const merged = mergeHistoryPage(prev, {
      provider: 'codex',
      offset: 0,
      sessions: [row('a'), row('b')],
      total: 9,
      hasMore: true,
      success: true,
      favorites: { fresh: { favoritedAt: 2 } },
      capabilities: { canArchive: true } as HistoryData['capabilities'],
    });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual(['a', 'b']);
    expect(merged.total).toBe(9);
    expect(merged.hasMore).toBe(true);
    expect(merged.favorites).toEqual({ fresh: { favoritedAt: 2 } });
    expect(merged.success).toBe(true);
  });

  it('appends later pages onto the loaded prefix', () => {
    const prev: HistoryData = {
      success: true,
      sessions: [row('a'), row('b')],
      total: 4,
      favorites: { a: { favoritedAt: 1 } },
      hasMore: true,
    };
    const merged = mergeHistoryPage(prev, {
      provider: 'codex',
      offset: 2,
      sessions: [row('c'), row('d')],
      total: 4,
      hasMore: false,
    });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual(['a', 'b', 'c', 'd']);
    expect(merged.hasMore).toBe(false);
    // Page-independent metadata rides only on the first page; later pages keep it.
    expect(merged.favorites).toEqual({ a: { favoritedAt: 1 } });
  });

  it('flags the error without dropping already loaded rows', () => {
    const prev: HistoryData = { success: true, sessions: [row('a')], hasMore: true };
    const merged = mergeHistoryPage(prev, { provider: 'codex', offset: 1, sessions: [], total: 9, hasMore: true });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual(['a']);
    expect(merged.hasMore).toBe(true);
  });
});
