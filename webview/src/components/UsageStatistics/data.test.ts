import { describe, expect, it } from 'vitest';
import { amount, money, usageSummary, type Totals } from './data';

// Aggregation itself runs on the backend (UsageReportAggregatorTest); only the
// display formatting stays in the webview.
const entry = (over: Partial<Totals>): Totals => ({
  label: '',
  n: 0,
  input: 0,
  output: 0,
  cache: 0,
  reasoning: 0,
  known: true,
  usd: 0,
  unpriced: false,
  chats: 0,
  ...over,
});

describe('usage display formatting', () => {
  it('abbreviates large token totals while keeping the cost and chat count in tooltips', () => {
    const info = entry({ n: 4_567_890_123, usd: 12.53, chats: 547 });
    expect(usageSummary('Codex', info, '547 chats')).toBe('Codex\n4.57B Token · $12.53 · 547 chats');
  });

  it('keeps unpriced tokens out of the cost but marks the total as a lower bound', () => {
    expect(money(entry({ n: 110, usd: 1, unpriced: true }))).toBe('≥ $1.00');
    expect(money(entry({ n: 10, unpriced: true }))).toBe('—');
    expect(money(entry({ usd: 0 }))).toBe('$0.00');
  });

  it('moves to the next unit when rounding reaches 1000', () => {
    expect(amount(999)).toBe('999');
    expect(amount(1_500)).toBe('1.5K');
    expect(amount(999_994)).toBe('999.99K');
    expect(amount(999_999)).toBe('1M');
    expect(amount(999_999_999)).toBe('1B');
  });
});
