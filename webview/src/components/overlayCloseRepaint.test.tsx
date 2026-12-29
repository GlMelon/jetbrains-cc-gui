import { act, render } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { forceWebviewRepaint } from '../utils/forceWebviewRepaint';
import ConfirmDialog from './ConfirmDialog';

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

vi.mock('../utils/forceWebviewRepaint', () => ({
  forceWebviewRepaint: vi.fn(),
}));

const noop = () => {};

describe('overlay close repaint (BaseDialog-backed dialogs)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('repaints after the leaving animation unmounts the dialog, and once more shortly after', () => {
    const view = render(<ConfirmDialog isOpen title="t" message="m" onConfirm={noop} onCancel={noop} />);
    expect(forceWebviewRepaint).not.toHaveBeenCalled();

    // Closing starts the leaving animation; the repaint fires once the dialog
    // has actually left the page (animationDuration defaults to 320 for pop).
    view.rerender(<ConfirmDialog isOpen={false} title="t" message="m" onConfirm={noop} onCancel={noop} />);
    expect(forceWebviewRepaint).not.toHaveBeenCalled();

    act(() => {
      vi.advanceTimersByTime(320);
    });
    expect(forceWebviewRepaint).toHaveBeenCalledTimes(1);

    act(() => {
      vi.advanceTimersByTime(500);
    });
    expect(forceWebviewRepaint).toHaveBeenCalledTimes(2);
  });

  it('does not repaint while it was never open', () => {
    const view = render(<ConfirmDialog isOpen={false} title="t" message="m" onConfirm={noop} onCancel={noop} />);
    view.unmount();
    act(() => {
      vi.advanceTimersByTime(1000);
    });

    expect(forceWebviewRepaint).not.toHaveBeenCalled();
  });

  it('repaints when the dialog unmounts while open (parent conditional render)', () => {
    const view = render(<ConfirmDialog isOpen title="t" message="m" onConfirm={noop} onCancel={noop} />);
    view.unmount();
    act(() => {
      vi.advanceTimersByTime(1000);
    });

    expect(forceWebviewRepaint).toHaveBeenCalledTimes(2);
  });
});
