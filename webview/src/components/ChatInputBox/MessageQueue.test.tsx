import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { MessageQueue } from './MessageQueue';
import type { QueuedMessage } from '../../hooks/useMessageQueue';

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: { position?: number }) =>
      options?.position !== undefined ? `${key}:${options.position}` : key,
  }),
}));

const items: QueuedMessage[] = [
  { id: 'q1', content: 'first', queuedAt: 1 },
  { id: 'q2', content: 'second', queuedAt: 2 },
];

describe('MessageQueue', () => {
  it('renders a send-now button per row and reports the clicked id', () => {
    const onSendNow = vi.fn();
    render(<MessageQueue queue={items} onRemove={() => {}} onSendNow={onSendNow} />);

    const buttons = screen.getAllByTitle('chat.queue.sendNow');
    expect(buttons).toHaveLength(items.length);

    fireEvent.click(buttons[0]);
    expect(onSendNow).toHaveBeenCalledWith('q2');
  });

  it('exposes an accessible label with the queue position', () => {
    render(<MessageQueue queue={items} onRemove={() => {}} onSendNow={() => {}} />);

    // Display is reversed: the first row shows the last queue position.
    expect(screen.getByLabelText('chat.queue.sendNowLabel:2')).toBeTruthy();
    expect(screen.getByLabelText('chat.queue.sendNowLabel:1')).toBeTruthy();
  });

  it('omits the send-now action when no handler is provided', () => {
    const { container } = render(<MessageQueue queue={items} onRemove={() => {}} />);

    expect(container.querySelector('.message-queue-send-now')).toBeNull();
    expect(container.querySelectorAll('.message-queue-edit')).toHaveLength(0);
  });

  it('renders the steer action only when a handler and the capability bit are present', () => {
    const onSteer = vi.fn();
    const { container, rerender } = render(
      <MessageQueue queue={items} onRemove={() => {}} onSteer={onSteer} />
    );
    // No capability bit → no steer button.
    expect(container.querySelector('.message-queue-steer')).toBeNull();

    rerender(
      <MessageQueue queue={items} onRemove={() => {}} onSteer={onSteer} canSteer />
    );
    const buttons = screen.getAllByTitle('chat.queue.steer');
    expect(buttons).toHaveLength(items.length);
    fireEvent.click(buttons[0]);
    expect(onSteer).toHaveBeenCalledWith('q2');
  });
});
