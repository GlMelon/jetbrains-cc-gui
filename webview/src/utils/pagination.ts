/**
 * Pagination helpers shared by paged views (history session list).
 * Pure functions so the page-sequence contract is unit-testable.
 */

/** Default session rows per history page (the backend clamps to its maximum). */
export const HISTORY_PAGE_SIZE = 20;

/** Page-size options offered by the history pager. */
export const HISTORY_PAGE_SIZES: readonly number[] = [10, 20, 50];

/** Compact page sequence for a pager: all pages when total ≤ 7, otherwise
 *  1, last, the current page and its neighbours with `…` gaps in between. */
export function pageSequence(totalPages: number, currentPage: number): Array<number | '…'> {
  const clampedTotal = Math.max(1, totalPages);
  const clampedCurrent = clampPage(currentPage, clampedTotal);
  if (clampedTotal <= 7) {
    return Array.from({ length: clampedTotal }, (_, i) => i + 1);
  }
  const wanted = new Set([1, clampedTotal, clampedCurrent, clampedCurrent - 1, clampedCurrent + 1]);
  const pages = [...wanted].filter((p) => p >= 1 && p <= clampedTotal).sort((a, b) => a - b);
  const sequence: Array<number | '…'> = [];
  let previous = 0;
  for (const page of pages) {
    if (page - previous > 1) {
      sequence.push('…');
    }
    sequence.push(page);
    previous = page;
  }
  return sequence;
}

/** Clamps a user-entered page number into [1, totalPages]. */
export function clampPage(page: number, totalPages: number): number {
  if (!Number.isFinite(page)) {
    return 1;
  }
  return Math.min(Math.max(1, Math.floor(page)), Math.max(1, totalPages));
}
