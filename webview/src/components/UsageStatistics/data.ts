// Report payload shapes mirrored from the backend UsageReportAggregator (SSOT: Java).
// Pure display formatting stays here; aggregation runs on the backend (GET_USAGE_REPORT).
export const sources = ['Codex', 'Claude', 'Antigravity', 'DSH', 'Gemini', 'OpenCode'] as const;
export type Source = (typeof sources)[number];
export const colors = ['#508fff', '#e3845c', '#39b991', '#ae87ee', '#e2b43f', '#46bfd5'];
export const color = (source: Source) => colors[sources.indexOf(source)];

export interface ScanProgress {
  total: number;
  done: number;
  failed: number;
}
export interface ScanStatus {
  phase: string;
  sources?: Partial<Record<Source, ScanProgress>>;
  updated?: number;
}
export interface UsageFilter {
  period: number;
  from: string;
  to: string;
  source: Source | '';
  today: string;
}
export interface Totals {
  label: string;
  n: number;
  input: number;
  output: number;
  cache: number;
  reasoning: number;
  known: boolean;
  usd: number;
  unpriced: boolean;
  chats: number;
  // The backend always emits the per-source stack map, empty when nothing stacked here.
  stacks: Partial<Record<Source, Totals>>;
  // Only model breakdown rows carry the owning source; gson omits the null elsewhere.
  source?: Source;
}
// A daily/heat/trend slot or a model breakdown row; both are Totals to the renderer.
export type Point = Totals;
export interface Report {
  from: string;
  to: string;
  first: string;
  source: Source | '';
  info: Totals;
  whole: Totals;
  week: Totals;
  month: Totals;
  daily: Totals[];
  heat: Totals[];
  active: string[];
  trend: Totals[];
  models: (Totals & { source: Source })[];
  providers: { name: Source; size: number }[];
  projects: Totals[];
}
export function iso(date: Date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}
export function shift(date: string, delta: number) {
  return new Date(Date.parse(date) + delta * 86400000).toISOString().slice(0, 10);
}
export const amount = (n: number) => {
  for (const [k, unit] of [
    [1e12, 'T'],
    [1e9, 'B'],
    [1e6, 'M'],
    [1e3, 'K'],
  ] as const) {
    // Switch units where toFixed(2) would round up to 1000, so 999_999 reads 1M rather than 1000K.
    if (n >= k * 0.999995) return +(n / k).toFixed(2) + unit;
  }
  return Math.round(n).toLocaleString();
};
const dollars = new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
// A total with unpriced tokens shows its priced part as a lower bound, or — when nothing is priced.
export const money = ({ usd, unpriced }: Pick<Totals, 'usd' | 'unpriced'>) =>
  unpriced && !usd ? '—' : (unpriced ? '≥ ' : '') + '$' + dollars.format(usd);
export const pct = (n: number, total: number) => (total ? ((100 * n) / total).toFixed(2) + '%' : '—');
export const count = (v: Totals) => v.chats || (v.n ? null : 0);
export const chats = (v: Totals) => count(v)?.toLocaleString() ?? '—';
export const parts = ['input', 'output', 'cache', 'reasoning'] as const;
export function usageSummary(title: string, entry: Totals, chatCount?: string) {
  const summary = amount(entry.n) + ' Token · ' + money(entry);
  return title + '\n' + summary + (chatCount ? ' · ' + chatCount : '');
}
