import { useState, useMemo, useRef, useEffect } from 'react';
import type { MessageBlockToolStatus } from '../../generated/protocol';
import { useTranslation } from 'react-i18next';
import type { ToolInput, ToolResultBlock } from '../../types';
import { openFile, showDiff, showEditableDiff, refreshFile } from '../../utils/bridge';
import { getFileIcon } from '../../utils/fileIcons';
import { resolveToolTarget, getToolLineInfo } from '../../utils/toolPresentation';
import { normalizeToolInput } from '../../utils/toolInputNormalization';
import { isToolLifecycleTerminal } from '../../utils/toolLifecycle';
import { useResolvedFileLinkTooltip } from '../../hooks/useResolvedFileLinkTooltip';
import { DiffIcon, EditIcon, RefreshIcon } from '../Icons';
import { StatusIndicator } from './StatusIndicator';

interface EditItem {
  toolId?: string;
  filePath: string;
  openPath: string;
  displayPath: string;
  fileName: string;
  oldString: string;
  newString: string;
  /** The edit replaced every occurrence, which matters when the batch diff is rebuilt. */
  replaceAll?: boolean;
  additions: number;
  deletions: number;
  lineStart?: number;
  lineEnd?: number;
  isCompleted: boolean;
  isError: boolean;
}

/**
 * One list row: every edit of the batch that targets the same file. Row
 * identity is the file path, so a merged row stays stable (and stays open)
 * while further edits of the same file stream in.
 */
interface EditRow {
  filePath: string;
  openPath: string;
  displayPath: string;
  fileName: string;
  edits: EditItem[];
  /** Summed over the batch so the row shows the combined diff size. */
  additions: number;
  deletions: number;
  /** First location any edit of the file reported; the click-to-open target. */
  lineStart?: number;
  lineEnd?: number;
  /** Settled only once every edit settled; a failed edit counts as settled. */
  isCompleted: boolean;
  isError: boolean;
}

interface EditToolGroupBlockProps {
  items: Array<{
    name?: string;
    input?: ToolInput;
    result?: ToolResultBlock | null;
    toolStatus?: MessageBlockToolStatus;
  }>;
}

const ITEM_HEIGHT = 32;

const CONTAINER_STYLE: React.CSSProperties = { margin: '12px 0' };

const DETAILS_STYLE: React.CSSProperties = {
  padding: '6px 8px',
  border: 'none',
  display: 'flex',
  flexDirection: 'column',
  gap: '0',
  overflowY: 'auto',
  overflowX: 'hidden',
};

const TITLE_SECTION_STYLE: React.CSSProperties = { overflow: 'hidden' };

const TITLE_TEXT_STYLE: React.CSSProperties = { flexShrink: 0 };

const TITLE_SUMMARY_STYLE: React.CSSProperties = {
  color: 'var(--text-secondary)',
  marginLeft: '4px',
  flexShrink: 0,
};

const TOTAL_STATS_STYLE: React.CSSProperties = {
  marginLeft: '12px',
  fontSize: '12px',
  fontFamily: 'var(--idea-editor-font-family, monospace)',
  fontWeight: 600,
  whiteSpace: 'nowrap',
  flexShrink: 0,
};

const ADDED_TEXT_STYLE: React.CSSProperties = { color: 'var(--diff-added-accent)' };
const DELETED_TEXT_STYLE: React.CSSProperties = { color: 'var(--diff-deleted-accent)' };
const STATS_SPACER_STYLE: React.CSSProperties = { margin: '0 4px' };

const FILE_ICON_STYLE: React.CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  width: '16px',
  height: '16px',
  flexShrink: 0,
};

const FILE_NAME_STYLE: React.CSSProperties = {
  fontSize: '12px',
  color: 'var(--text-primary)',
  overflow: 'hidden',
  textOverflow: 'ellipsis',
  whiteSpace: 'nowrap',
  flex: 1,
  minWidth: 0,
  cursor: 'pointer',
};

const ITEM_STATS_STYLE: React.CSSProperties = {
  fontSize: '11px',
  fontFamily: 'var(--idea-editor-font-family, monospace)',
  fontWeight: 600,
  whiteSpace: 'nowrap',
  flexShrink: 0,
  display: 'inline-flex',
  alignItems: 'center',
  gap: '6px',
};

const LINE_INFO_STYLE: React.CSSProperties = { color: 'var(--text-secondary)' };

const ITEM_STATS_SPACER_STYLE: React.CSSProperties = { margin: '0 2px' };

const ACTIONS_STYLE: React.CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  gap: '4px',
  flexShrink: 0,
};

const ACTION_ICON_STYLE: React.CSSProperties = { fontSize: '12px' };

const STATUS_INDICATOR_STYLE: React.CSSProperties = { marginLeft: '4px' };

const FILE_LIST_ITEM_STYLE: React.CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  padding: '4px 8px',
  borderRadius: '4px',
  minHeight: `${ITEM_HEIGHT}px`,
  flexShrink: 0,
  gap: '8px',
};

/**
 * Compute diff statistics (additions and deletions count)
 */
function computeDiffStats(oldString: string, newString: string): { additions: number; deletions: number } {
  const oldLines = oldString ? oldString.split('\n') : [];
  const newLines = newString ? newString.split('\n') : [];

  if (oldLines.length === 0 && newLines.length === 0) {
    return { additions: 0, deletions: 0 };
  }
  if (oldLines.length === 0) {
    return { additions: newLines.length, deletions: 0 };
  }
  if (newLines.length === 0) {
    return { additions: 0, deletions: oldLines.length };
  }

  // Simple LCS-based diff count
  const m = oldLines.length;
  const n = newLines.length;
  const dp: number[][] = Array(m + 1).fill(null).map(() => Array(n + 1).fill(0));

  for (let i = 1; i <= m; i++) {
    for (let j = 1; j <= n; j++) {
      if (oldLines[i - 1] === newLines[j - 1]) {
        dp[i][j] = dp[i - 1][j - 1] + 1;
      } else {
        dp[i][j] = Math.max(dp[i - 1][j], dp[i][j - 1]);
      }
    }
  }

  let additions = 0;
  let deletions = 0;
  let i = m, j = n;

  while (i > 0 || j > 0) {
    if (i > 0 && j > 0 && oldLines[i - 1] === newLines[j - 1]) {
      i--; j--;
    } else if (j > 0 && (i === 0 || dp[i][j - 1] >= dp[i - 1][j])) {
      additions++;
      j--;
    } else {
      deletions++;
      i--;
    }
  }

  return { additions, deletions };
}

/**
 * Parse item to EditItem
 */
function parseEditItem(item: { name?: string; input?: ToolInput; result?: ToolResultBlock | null; toolStatus?: MessageBlockToolStatus }): EditItem | null {
  const result = item.result;
  const input = item.input ? normalizeToolInput(item.name, item.input) : item.input;
  if (!input) return null;

  const target = resolveToolTarget({
    ...input,
    file_path: (typeof input.file_path === 'string' ? input.file_path : undefined) ??
      (typeof input.filePath === 'string' ? input.filePath : undefined),
    target_file: (typeof input.target_file === 'string' ? input.target_file : undefined) ??
      (typeof input.targetFile === 'string' ? input.targetFile : undefined),
  }, item.name);

  if (!target) return null;

  const oldString =
    (typeof input.old_string === 'string' ? input.old_string : undefined) ??
    (typeof input.oldString === 'string' ? input.oldString : undefined) ??
    '';
  const newString =
    (typeof input.new_string === 'string' ? input.new_string : undefined) ??
    (typeof input.newString === 'string' ? input.newString : undefined) ??
    '';

  const { additions, deletions } = computeDiffStats(oldString, newString);
  const lineInfo = getToolLineInfo(input, target, result);
  const isCompleted = isToolLifecycleTerminal(item.toolStatus, result);
  const isError = isCompleted && result?.is_error === true;

  return {
    filePath: target.rawPath,
    openPath: target.openPath,
    displayPath: target.displayPath,
    fileName: target.cleanFileName,
    oldString,
    newString,
    replaceAll: typeof input.replace_all === 'boolean' ? input.replace_all
      : typeof input.replaceAll === 'boolean' ? input.replaceAll : undefined,
    additions,
    deletions,
    lineStart: lineInfo.start,
    lineEnd: lineInfo.end,
    isCompleted,
    isError,
  };
}

/**
 * Merge edits that target the same file into one row, keeping first-seen file
 * order. Additions/deletions are summed; the row settles (and its error state
 * shows) as soon as any edit failed or all edits settled.
 */
function buildEditRows(editItems: EditItem[]): EditRow[] {
  const rowByPath = new Map<string, EditRow>();
  const rows: EditRow[] = [];
  for (const item of editItems) {
    const existing = rowByPath.get(item.filePath);
    if (existing) {
      existing.edits.push(item);
      existing.additions += item.additions;
      existing.deletions += item.deletions;
      if (existing.lineStart === undefined) {
        existing.lineStart = item.lineStart;
        existing.lineEnd = item.lineEnd;
      }
      existing.isCompleted = existing.isCompleted && (item.isCompleted || item.isError);
      existing.isError = existing.isError || item.isError;
      continue;
    }
    const row: EditRow = {
      filePath: item.filePath,
      openPath: item.openPath,
      displayPath: item.displayPath,
      fileName: item.fileName,
      edits: [item],
      additions: item.additions,
      deletions: item.deletions,
      lineStart: item.lineStart,
      lineEnd: item.lineEnd,
      isCompleted: item.isCompleted || item.isError,
      isError: item.isError,
    };
    rowByPath.set(item.filePath, row);
    rows.push(row);
  }
  return rows;
}

/**
 * Get file icon SVG by file name (with extension).
 */
function getFileIconSvg(fileName: string): string {
  const extension = fileName.includes('.') ? fileName.split('.').pop() : '';
  return getFileIcon(extension ?? '', fileName);
}

interface EditFileItemProps {
  row: EditRow;
  onFileClick: (row: EditRow, e: React.MouseEvent) => void;
  onShowDiff: (row: EditRow, e: React.MouseEvent) => void;
  onRefresh: (filePath: string, e: React.MouseEvent) => void;
  t: (key: string, opts?: Record<string, unknown>) => string;
}

const EditFileItem = ({ row, onFileClick, onShowDiff, onRefresh, t }: EditFileItemProps) => {
  const fileLinkTooltip = useResolvedFileLinkTooltip(row.filePath, row.displayPath);
  const isMerged = row.edits.length > 1;

  return (
    <div className="file-list-item" style={FILE_LIST_ITEM_STYLE}>
      <span
        style={FILE_ICON_STYLE}
        dangerouslySetInnerHTML={{ __html: getFileIconSvg(row.fileName) }}
      />
      <span
        className="clickable-file"
        onClick={(e) => onFileClick(row, e)}
        style={FILE_NAME_STYLE}
        {...fileLinkTooltip}
      >
        {row.displayPath}
      </span>

      {(row.lineStart || isMerged || row.additions > 0 || row.deletions > 0) && (
        <span style={ITEM_STATS_STYLE}>
          {isMerged ? (
            <span style={LINE_INFO_STYLE}>
              {t('tools.editGroupEditCount', { count: row.edits.length })}
            </span>
          ) : row.lineStart && (
            <span style={LINE_INFO_STYLE}>
              {row.lineEnd && row.lineEnd !== row.lineStart
                ? t('tools.lineRange', { start: row.lineStart, end: row.lineEnd })
                : t('tools.lineSingle', { line: row.lineStart })}
            </span>
          )}
          {row.additions > 0 && <span style={ADDED_TEXT_STYLE}>+{row.additions}</span>}
          {row.additions > 0 && row.deletions > 0 && <span style={ITEM_STATS_SPACER_STYLE} />}
          {row.deletions > 0 && <span style={DELETED_TEXT_STYLE}>-{row.deletions}</span>}
        </span>
      )}

      <div style={ACTIONS_STYLE}>
        <button
          onClick={(e) => onShowDiff(row, e)}
          title={t('tools.showDiffInIdea')}
          className="edit-group-action-btn"
        >
          <DiffIcon size={16} style={ACTION_ICON_STYLE} />
        </button>
        <button
          onClick={(e) => onRefresh(row.openPath, e)}
          title={t('tools.refreshFileInIdea')}
          className="edit-group-action-btn"
        >
          <RefreshIcon size={16} style={ACTION_ICON_STYLE} />
        </button>
      </div>

      <StatusIndicator isError={row.isError} isCompleted={row.isCompleted} style={STATUS_INDICATOR_STYLE} />
    </div>
  );
};

const EditToolGroupBlock = ({ items }: EditToolGroupBlockProps) => {
  const [expanded, setExpanded] = useState(true);
  const { t } = useTranslation();
  const listRef = useRef<HTMLDivElement>(null);
  const prevItemCountRef = useRef(0);
  const refreshedFilesRef = useRef<Set<string>>(new Set());

  // Parse all items
  const editItems = useMemo(() => {
    return items
      .map(item => parseEditItem(item))
      .filter((item): item is EditItem => item !== null);
  }, [items]);

  // Merge same-file edits into one row per file (first-seen order preserved).
  const editRows = useMemo(() => buildEditRows(editItems), [editItems]);

  // Auto-refresh completed files in IDEA
  useEffect(() => {
    editItems.forEach(item => {
      if (item.isCompleted && !item.isError && !refreshedFilesRef.current.has(item.filePath)) {
        refreshedFilesRef.current.add(item.filePath);
        refreshFile(item.openPath);
      }
    });
  }, [editItems]);

  // Auto-scroll to bottom when new rows are added
  useEffect(() => {
    if (listRef.current && editRows.length > prevItemCountRef.current) {
      listRef.current.scrollTo({ top: listRef.current.scrollHeight, behavior: 'smooth' });
    }
    prevItemCountRef.current = editRows.length;
  }, [editRows.length]);

  if (editItems.length === 0) {
    return null;
  }

  // Calculate totals
  const totalAdditions = editItems.reduce((sum, item) => sum + item.additions, 0);
  const totalDeletions = editItems.reduce((sum, item) => sum + item.deletions, 0);

  const headerStyle: React.CSSProperties = {
    borderBottom: expanded ? '1px solid var(--border-primary)' : undefined,
  };

  const handleFileClick = (row: EditRow, e: React.MouseEvent) => {
    e.stopPropagation();
    openFile(row.openPath, row.lineStart, row.lineEnd);
  };

  const handleShowDiff = (row: EditRow, e: React.MouseEvent) => {
    e.stopPropagation();
    if (row.edits.length > 1) {
      // A merged row diffs the whole batch through the editable multi-op view.
      showEditableDiff(
        row.openPath,
        row.edits.map(({ oldString, newString, replaceAll }) => ({ oldString, newString, replaceAll })),
        'M',
      );
      return;
    }
    const item = row.edits[0];
    showDiff(row.openPath, item.oldString, item.newString, t('tools.editPrefix', { fileName: row.fileName }));
  };

  const handleRefresh = (filePath: string, e: React.MouseEvent) => {
    e.stopPropagation();
    refreshFile(filePath);
    window.addToast?.(t('tools.refreshFileInIdeaSuccess'), 'success');
  };

  return (
    <div className={`task-container ${expanded ? 'expanded' : ''}`} style={CONTAINER_STYLE}>
      <div
        className="task-header"
        onClick={() => setExpanded((prev) => !prev)}
        style={headerStyle}
      >
        <div className="task-title-section" style={TITLE_SECTION_STYLE}>
          <EditIcon size={16} className="tool-title-icon" />
          <span className="tool-title-text" style={TITLE_TEXT_STYLE}>
            {t('tools.editBatchTitle')}
          </span>
          <span className="tool-title-summary" style={TITLE_SUMMARY_STYLE}>
            ({editRows.length})
          </span>

          {(totalAdditions > 0 || totalDeletions > 0) && (
            <span style={TOTAL_STATS_STYLE}>
              {totalAdditions > 0 && <span style={ADDED_TEXT_STYLE}>+{totalAdditions}</span>}
              {totalAdditions > 0 && totalDeletions > 0 && <span style={STATS_SPACER_STYLE} />}
              {totalDeletions > 0 && <span style={DELETED_TEXT_STYLE}>-{totalDeletions}</span>}
            </span>
          )}
        </div>
      </div>

      <div className="task-details-accordion">
        <div
          ref={listRef}
          className="task-details file-list-container"
          style={DETAILS_STYLE}
        >
          {editRows.map((row, index) => (
            <EditFileItem
              key={`${row.openPath}:${index}`}
              row={row}
              onFileClick={handleFileClick}
              onShowDiff={handleShowDiff}
              onRefresh={handleRefresh}
              t={t}
            />
          ))}
        </div>
      </div>
    </div>
  );
};

export default EditToolGroupBlock;
