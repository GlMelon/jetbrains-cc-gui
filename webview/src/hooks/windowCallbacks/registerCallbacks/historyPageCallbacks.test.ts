import { describe, expect, it } from 'vitest';
import { mergeHistoryPage } from './historyPageCallbacks';
import type { HistoryData } from '../../../types';

const row = (sessionId: string) => ({ sessionId, title: sessionId, lastTimestamp: '2026-01-01T00:00:00Z' });

describe('mergeHistoryPage', () => {
  it('replaces the list wholesale and carries metadata on the first page', () => {
    const prev: HistoryData = {
      success: true,
      sessions: [row('stale-a'), row('stale-b')],
      favorites: { old: { favoritedAt: 1 } },
    };
    const merged = mergeHistoryPage(prev, {
      provider: 'codex',
      offset: 0,
      sessions: [row('a'), row('b')],
      total: 512,
      sessionCount: 137,
      hasMore: true,
      success: true,
      favorites: { fresh: { favoritedAt: 2 } },
      capabilities: { canArchive: true } as HistoryData['capabilities'],
    });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual(['a', 'b']);
    expect(merged.total).toBe(512);
    expect(merged.sessionCount).toBe(137);
    expect(merged.offset).toBe(0);
    expect(merged.hasMore).toBe(true);
    expect(merged.favorites).toEqual({ fresh: { favoritedAt: 2 } });
    expect(merged.success).toBe(true);
  });

  it('replaces the list on a later page and keeps page-independent metadata', () => {
    const prev: HistoryData = {
      success: true,
      sessions: [row('a')],
      total: 137,
      favorites: { a: { favoritedAt: 1 } },
      capabilities: { canArchive: true } as HistoryData['capabilities'],
    };
    const merged = mergeHistoryPage(prev, {
      provider: 'codex',
      offset: 20,
      sessions: [row('u'), row('v')],
      total: 512,
      sessionCount: 137,
      hasMore: true,
    });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual(['u', 'v']);
    expect(merged.offset).toBe(20);
    // The legacy total (message count) passes through untouched on later pages.
    expect(merged.total).toBe(512);
    expect(merged.sessionCount).toBe(137);
    expect(merged.favorites).toEqual({ a: { favoritedAt: 1 } });
    expect(merged.capabilities).toEqual({ canArchive: true });
    expect(merged.success).toBe(true);
  });

  it('flags the error and marks the end of paging without dropping the shown page', () => {
    const prev: HistoryData = { success: true, sessions: [row('a')], offset: 40, hasMore: true };
    const merged = mergeHistoryPage(prev, { provider: 'codex', offset: 40, sessions: [], total: 9, hasMore: false });

    expect(merged.sessions?.map((s) => s.sessionId)).toEqual([]);
    expect(merged.hasMore).toBe(false);
  });
});
