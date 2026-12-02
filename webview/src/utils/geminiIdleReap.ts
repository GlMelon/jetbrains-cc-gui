/**
 * Normalizes the idle-reap input draft to a value the backend will accept.
 *
 * Format check only. The window's range and rounding rules ([0, 1440],
 * fractions in (0, 1) round up to 1) belong to the backend
 * (CodemossSettingsService.clampGeminiIdleReapMinutes): it persists the
 * clamped value and echoes it back on setting.gemini_idle_reap_minutes, and
 * the card restores its input from that echo. Nothing here clamps or holds a
 * default, so the two sides cannot drift.
 *
 * Unlike the permission-dialog timeout (which maps invalid input to its
 * default), a blank or non-numeric draft yields null = "no change": the card
 * restores the previous authoritative value and sends nothing. Silently
 * flipping a disabled watchdog (0) back to the enabled default on an
 * abandoned edit would be a kill-direction regression; Escape/blank must
 * revert, not commit.
 *
 * @param raw Raw user input draft or numeric value.
 * @returns the number to hand to the backend, or null when the draft carries
 *   no committable value (blank / non-numeric / non-finite).
 */
export function parseGeminiIdleReapDraft(raw: unknown): number | null {
  const parsed =
    typeof raw === 'number'
      ? raw
      : typeof raw === 'string' && raw.trim() !== ''
        ? Number(raw)
        : Number.NaN;
  return Number.isFinite(parsed) ? parsed : null;
}
