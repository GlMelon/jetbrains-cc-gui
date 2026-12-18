import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import EditToolGroupBlock from './EditToolGroupBlock';

const bridgeMocks = vi.hoisted(() => ({
  openFile: vi.fn(),
  showDiff: vi.fn(),
  showEditableDiff: vi.fn(),
  refreshFile: vi.fn(),
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, opts?: Record<string, unknown>) =>
      opts && 'count' in opts ? `${key}:${opts.count}` : key,
  }),
}));

vi.mock('../../utils/bridge', () => ({
  openFile: bridgeMocks.openFile,
  showDiff: bridgeMocks.showDiff,
  showEditableDiff: bridgeMocks.showEditableDiff,
  refreshFile: bridgeMocks.refreshFile,
}));

const editInput = (filePath: string, oldString: string, newString: string) => ({
  name: 'Edit',
  input: { file_path: filePath, old_string: oldString, new_string: newString },
  result: { type: 'tool_result' as const, is_error: false, content: 'ok' },
  toolStatus: 'completed' as const,
});

describe('EditToolGroupBlock', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('merges same-file edits into one row with summed stats and an edit count', () => {
    const items = [
      editInput('/repo/a.ts', 'one\n', 'ONE\n'),
      editInput('/repo/a.ts', 'two\n', 'TWO\n\nTHREE\n'),
      editInput('/repo/b.ts', 'x\n', 'X\n'),
    ];
    const { container } = render(<EditToolGroupBlock items={items} />);

    const rows = container.querySelectorAll('.file-list-item');
    expect(rows).toHaveLength(2);

    const mergedRow = screen.getByText('a.ts').closest('.file-list-item') as HTMLElement;
    expect(mergedRow.textContent).toContain('tools.editGroupEditCount:2');
    expect(mergedRow.textContent).toContain('+4');
    expect(mergedRow.textContent).toContain('-2');

    const singleRow = screen.getByText('b.ts').closest('.file-list-item') as HTMLElement;
    expect(singleRow.textContent).not.toContain('tools.editGroupEditCount');
    expect(singleRow.textContent).toContain('+1');
    expect(singleRow.textContent).toContain('-1');
  });

  it('opens the batch editable diff for a merged row and a plain diff for a single edit', () => {
    const items = [
      editInput('/repo/a.ts', 'one\n', 'ONE\n'),
      editInput('/repo/a.ts', 'two\n', 'TWO\n'),
    ];
    const { container } = render(<EditToolGroupBlock items={items} />);

    const mergedRow = screen.getByText('a.ts').closest('.file-list-item') as HTMLElement;
    fireEvent.click(mergedRow.querySelector('.edit-group-action-btn') as HTMLElement);
    expect(bridgeMocks.showEditableDiff).toHaveBeenCalledTimes(1);
    const [path, operations, status] = bridgeMocks.showEditableDiff.mock.calls[0];
    expect(path).toBe('/repo/a.ts');
    expect(operations).toEqual([
      { oldString: 'one\n', newString: 'ONE\n', replaceAll: undefined },
      { oldString: 'two\n', newString: 'TWO\n', replaceAll: undefined },
    ]);
    expect(status).toBe('M');
    expect(bridgeMocks.showDiff).not.toHaveBeenCalled();

    bridgeMocks.showEditableDiff.mockClear();
    const { container: singleContainer } = render(
      <EditToolGroupBlock items={[editInput('/repo/b.ts', 'x\n', 'X\n')]} />,
    );
    const singleRow = singleContainer.querySelector('.file-list-item') as HTMLElement;
    fireEvent.click(singleRow.querySelector('.edit-group-action-btn') as HTMLElement);
    expect(bridgeMocks.showEditableDiff).not.toHaveBeenCalled();
    expect(bridgeMocks.showDiff).toHaveBeenCalledTimes(1);
  });

  it('keeps the per-file refresh dedupe while a merged row streams in', () => {
    const first = [editInput('/repo/a.ts', 'one\n', 'ONE\n')];
    const view = render(<EditToolGroupBlock items={first} />);
    expect(bridgeMocks.refreshFile).toHaveBeenCalledTimes(1);

    view.rerender(<EditToolGroupBlock items={[...first, editInput('/repo/a.ts', 'two\n', 'TWO\n')]} />);
    expect(bridgeMocks.refreshFile).toHaveBeenCalledTimes(1);
  });
});
