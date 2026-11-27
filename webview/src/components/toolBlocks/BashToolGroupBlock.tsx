import { useState, useMemo, useRef, useEffect, useCallback } from 'react';
import type { MessageBlockToolStatus } from '../../generated/protocol';
import { useTranslation } from 'react-i18next';
import type { ToolInput, ToolResultBlock } from '../../types';
import { isToolLifecycleTerminal } from '../../utils/toolLifecycle';
import { copyToClipboard } from '../../utils/copyUtils';
import { CheckIcon, AlertIcon, XCircleIcon } from '../Icons';
import { StatusIndicator } from './StatusIndicator';

interface BashItem {
  command: string;
  description: string;
  output: string;
  isCompleted: boolean;
  isError: boolean;
  toolId?: string;
}

interface BashToolGroupBlockProps {
  items: Array<{
    name?: string;
    input?: ToolInput;
    result?: ToolResultBlock | null;
    toolStatus?: MessageBlockToolStatus;
    toolId?: string;
  }>;
  /** Denied tool IDs set, passed from parent instead of global window */
  deniedToolIds?: Set<string>;
}

const PROGRESS_ICON_STYLE: React.CSSProperties = { fontSize: '12px', marginRight: '4px' };
const ERROR_ICON_STYLE: React.CSSProperties = { fontSize: '14px', marginTop: '1px' };

/**
 * Parse item to BashItem
 */
function parseBashItem(
  item: {
    name?: string;
    input?: ToolInput;
    result?: ToolResultBlock | null;
    toolStatus?: MessageBlockToolStatus;
    toolId?: string;
  },
  deniedToolIds?: Set<string>,
): BashItem | null {
  const { input, result, toolId } = item;
  if (!input) return null;

  const command = typeof input.command === 'string' ? input.command.trim() : '';
  const description = typeof input.description === 'string' ? input.description.trim() : '';
  if (!command && !description) return null;

  let output = '';
  if (result) {
    const content = result.content;
    if (typeof content === 'string') {
      output = content;
    } else if (Array.isArray(content)) {
      output = content.map((block) => block.text ?? '').join('\n');
    }
  }

  const isDenied = toolId ? (deniedToolIds?.has(toolId) ?? false) : false;
  const isCompleted = isToolLifecycleTerminal(item.toolStatus, result) || isDenied;
  const isError = isDenied || (isCompleted && result?.is_error === true);

  return {
    command,
    description,
    output,
    isCompleted,
    isError,
    toolId,
  };
}

/**
 * Truncate command for display
 */
function truncateCommand(command: string, maxLength = 60): string {
  if (command.length <= maxLength) return command;
  return command.slice(0, maxLength) + '...';
}

const BashToolGroupBlock = ({ items, deniedToolIds }: BashToolGroupBlockProps) => {
  // Default expansion honours the user's "collapse batch groups by default"
  // preference (Behavior settings); manual toggles still work per block.
  const [expanded, setExpanded] = useState(() => {
    try {
      return localStorage.getItem('bashGroupDefaultCollapsed') !== 'true';
    } catch {
      return true;
    }
  });
  // Track which item detail is expanded
  const [expandedItemIndex, setExpandedItemIndex] = useState<number | null>(null);
  const [copiedIndex, setCopiedIndex] = useState<number | null>(null);
  const { t } = useTranslation();
  const listRef = useRef<HTMLDivElement>(null);
  const prevItemCountRef = useRef(0);

  // Parse all items
  const bashItems = useMemo(() => {
    return items
      .map((item) => parseBashItem(item, deniedToolIds))
      .filter((item): item is BashItem => item !== null);
  }, [items, deniedToolIds]);

  // Auto-scroll to bottom when new items are added
  useEffect(() => {
    if (listRef.current && bashItems.length > prevItemCountRef.current) {
      listRef.current.scrollTo({ top: listRef.current.scrollHeight, behavior: 'smooth' });
    }
    prevItemCountRef.current = bashItems.length;
  }, [bashItems.length]);

  // Calculate progress
  const completedCount = bashItems.filter((item) => item.isCompleted).length;
  const errorCount = bashItems.filter((item) => item.isError).length;
  const totalCount = bashItems.length;

  // Handle item click to toggle detail
  const handleItemClick = useCallback((index: number, e: React.MouseEvent) => {
    e.stopPropagation();
    setExpandedItemIndex((prev) => (prev === index ? null : index));
  }, []);

  // Row-level copy: copy the full command regardless of the truncated label
  const handleCopyCommand = useCallback((index: number, command: string, e: React.MouseEvent) => {
    e.stopPropagation();
    void copyToClipboard(command).then((copied) => {
      if (!copied) return;
      setCopiedIndex(index);
      window.setTimeout(() => setCopiedIndex((prev) => (prev === index ? null : prev)), 1200);
    });
  }, []);

  if (bashItems.length === 0) {
    return null;
  }

  // Progress summary text
  const getProgressSummary = () => {
    if (errorCount > 0) {
      return (
        <span className="bash-group-progress error">
          <AlertIcon size={16} style={PROGRESS_ICON_STYLE} />
          {errorCount} {t('tools.bashGroupFailed')}
        </span>
      );
    }
    if (completedCount === totalCount) {
      return (
        <span className="bash-group-progress completed">
          <CheckIcon size={16} style={PROGRESS_ICON_STYLE} />
          {t('tools.bashGroupAllCompleted')}
        </span>
      );
    }
    return (
      <span className="bash-group-progress">
        {completedCount}/{totalCount} {t('tools.bashGroupCompleted')}
      </span>
    );
  };

  const headerStyle: React.CSSProperties = {
    ...(expanded && { borderBottom: '1px solid var(--border-primary)' }),
  };

  return (
    <div className={`task-container bash-group-container ${expanded ? 'expanded' : ''}`}>
      {/* Header - always visible */}
      <div className="task-header bash-group-header" style={headerStyle} onClick={() => setExpanded((prev) => !prev)}>
        <div className="task-title-section">
          <span className="tool-title-text">
            {t('tools.bashGroupBatchRun')} ({totalCount})
          </span>
        </div>
        <div className="bash-group-summary">{getProgressSummary()}</div>
      </div>

      {/* Timeline list - grid accordion */}
      <div className="bash-group-accordion">
        <div ref={listRef} className="bash-group-timeline">
          {bashItems.map((item, index) => {
            const isLast = index === bashItems.length - 1;
            const isItemExpanded = expandedItemIndex === index;

            return (
              <div key={item.toolId || `bash-item-${index}`} className="bash-timeline-item">
                {/* Timeline connector - fixed gray */}
                <div className="bash-timeline-connector">
                  <div className={`bash-timeline-line ${isLast ? 'last' : ''}`} />
                  <div className="bash-timeline-node" />
                </div>

                {/* Item content */}
                <div
                  className={`bash-timeline-content ${isItemExpanded ? 'expanded' : ''}`}
                  onClick={(e) => handleItemClick(index, e)}
                >
                  <div className="bash-timeline-row">
                    <span
                      className={`bash-timeline-description ${item.description ? '' : 'bash-timeline-description-command'}`}
                    >
                      {item.description || truncateCommand(item.command)}
                    </span>
                    <button
                      type="button"
                      className={`bash-row-copy ${copiedIndex === index ? 'copied' : ''}`}
                      title={t('tools.bashGroupCopyCommand')}
                      aria-label={t('tools.bashGroupCopyCommand')}
                      onClick={(e) => handleCopyCommand(index, item.command, e)}
                    >
                      <span className={`codicon ${copiedIndex === index ? 'codicon-check' : 'codicon-copy'}`} />
                    </button>
                    <StatusIndicator isError={item.isError} isCompleted={item.isCompleted} />
                  </div>

                  {/* Expanded detail */}
                  {isItemExpanded && (
                    <div className="bash-timeline-detail">
                      <div className="bash-command-block">{item.command}</div>
                      {item.output && (
                        <div className={`bash-output-block ${item.isError ? 'error' : 'normal'}`}>
                          {item.isError && <XCircleIcon size={16} style={ERROR_ICON_STYLE} />}
                          <span className="bash-output-text">{item.output}</span>
                        </div>
                      )}
                    </div>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
};

export default BashToolGroupBlock;
