import type { TodoItem, FileChangeSummary, SubagentInfo, SubagentHistoryResponse } from '../../types';

export type TabType = 'todo' | 'subagent' | 'files';

export interface StatusPanelProps {
  todos: TodoItem[];
  fileChanges: FileChangeSummary[];
  subagents: SubagentInfo[];
  subagentHistories?: Record<string, SubagentHistoryResponse>;
  currentSessionId?: string | null;
  currentProvider: string;
  /** Whether the panel is expanded */
  expanded?: boolean;
  /** Whether the conversation is currently streaming (active) */
  isStreaming?: boolean;
  /** Callback when a file is successfully undone */
  onUndoFile?: (filePath: string) => void;
  /** Callback when all files are successfully discarded */
  onDiscardAll?: () => void;
  /** Callback when user clicks Keep All (accept changes as new baseline) */
  onKeepAll?: () => void;
}

export const statusClassMap: Record<TodoItem['status'], string> = {
  pending: 'status-pending',
  in_progress: 'status-in-progress',
  completed: 'status-completed',
  skipped: 'status-skipped',
  failed: 'status-failed',
};

/**
 * A plan step the provider will not change again. `failed` and `skipped` are
 * terminal as well, so the tab progress must count them or a plan that ends in
 * one of them looks stuck below N/N after the turn settles.
 */
export const isSettledTodoStatus = (status: TodoItem['status']): boolean =>
  status === 'completed' || status === 'failed' || status === 'skipped';
