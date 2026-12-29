import { memo, useCallback } from 'react';
import type { TFunction } from 'i18next';
import type { HistorySessionSummary } from '../../types';
import { HISTORY_EXPORT_FORMAT } from '../../generated/protocol';
import type { HistoryExportFormat } from '../../generated/protocol';
import { extractCommandMessageContent } from '../../utils/messageUtils';
import { isKnownHistoryMessageCount } from '../../utils/historyMessageCount';
import { ProviderModelIcon } from '../shared/ProviderModelIcon';
import { EditIcon, DownloadIcon, FileCodeIcon, FileTextIcon, TrashIcon, StarIcon, StarFilledIcon, CheckIcon, CloseIcon, CopyIcon, XCircleIcon, TerminalArrowIcon, InboxIcon, RefreshIcon, codiconToIcon } from '../Icons';

// Module-level style constants (avoid breaking memoization)
const PROVIDER_BADGE_STYLE: React.CSSProperties = {
  display: 'inline-flex',
  alignItems: 'center',
  marginRight: '8px',
  verticalAlign: 'middle',
};


// Entrypoints the backend conversion service actually knows how to rewrite
// (SessionConversionService only matches sdk-cli / claude-vscode patterns).
const CONVERTIBLE_ENTRYPOINTS = new Set(['sdk-cli', 'claude-vscode']);

function formatFileSize(bytes: number): { text: string; isMB: boolean } {
  if (bytes < 1024) return { text: `${bytes} B`, isMB: false };
  if (bytes < 1024 * 1024) return { text: `${(bytes / 1024).toFixed(1)} KB`, isMB: false };
  return { text: `${(bytes / (1024 * 1024)).toFixed(1)} MB`, isMB: true };
}

function formatTimeAgo(timestamp: string | undefined, t: TFunction): string {
  if (!timestamp) return '';
  const now = Date.now();
  const then = new Date(timestamp).getTime();
  const diffMs = now - then;
  const diffSec = Math.floor(diffMs / 1000);
  if (diffSec < 60) return t('history.timeAgo.justNow', '刚刚');
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return t('history.timeAgo.minutesAgo', '{{count}} 分钟前', { count: diffMin });
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return t('history.timeAgo.hoursAgo', '{{count}} 小时前', { count: diffHr });
  const diffDay = Math.floor(diffHr / 24);
  if (diffDay < 30) return t('history.timeAgo.daysAgo', '{{count}} 天前', { count: diffDay });
  const diffMonth = Math.floor(diffDay / 30);
  if (diffMonth < 12) return t('history.timeAgo.monthsAgo', '{{count}} 个月前', { count: diffMonth });
  const diffYear = Math.floor(diffMonth / 12);
  return t('history.timeAgo.yearsAgo', '{{count}} 年前', { count: diffYear });
}

function highlightText(text: string, query: string | undefined): React.ReactNode {
  if (!query) return text;
  const parts = text.split(new RegExp(`(${query.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')})`, 'gi'));
  return parts.map((part, i) =>
    part.toLowerCase() === query.toLowerCase()
      ? <mark key={i} style={{ backgroundColor: '#ffd700', color: '#000', padding: '0 2px' }}>{part}</mark>
      : part
  );
}

const stopPropagationHandler = (e: React.MouseEvent) => {
  e.stopPropagation();
};

interface HistoryListItemProps {
  session: HistorySessionSummary;
  isEditing: boolean;
  isSelected: boolean;
  isSelectionMode: boolean;
  isCopied: boolean;
  isCopyFailed: boolean;
  isActiveSession: boolean;
  editingTitle: string;
  searchQuery: string;
  t: TFunction;
  onItemClick: (session: HistorySessionSummary, isEditing: boolean) => void;
  onSelectionToggle: (sessionId: string) => void;
  onEditStart: (sessionId: string, currentTitle: string) => void;
  onEditSave: (sessionId: string, title: string) => void;
  onEditCancel: () => void;
  onEditTitleChange: (value: string) => void;
  canDelete: boolean;
  canArchive: boolean;
  onExport: (sessionId: string, title: string, format: HistoryExportFormat) => void;
  onPrintPdf: (sessionId: string, title: string) => void;
  onDelete: (sessionId: string) => void;
  onArchive: (sessionId: string) => void;
  onFavorite: (sessionId: string) => void;
  onCopySessionId: (sessionId: string) => void;
  onConvertToCliSession: (sessionId: string) => void;
  onRegenerateTitle?: (sessionId: string, provider?: string) => void;
  animationIndex?: number;
  isDeleting?: boolean;
  onAnimationEnd?: (sessionId: string) => void;
}

export const HistoryListItem = memo(({
  session,
  isEditing,
  isSelected,
  isSelectionMode,
  isCopied,
  isCopyFailed,
  isActiveSession,
  editingTitle,
  searchQuery,
  t,
  onItemClick,
  onSelectionToggle,
  onEditStart,
  onEditSave,
  onEditCancel,
  onEditTitleChange,
  canDelete,
  canArchive,
  onExport,
  onPrintPdf,
  onDelete,
  onArchive,
  onFavorite,
  onCopySessionId,
  onConvertToCliSession,
  onRegenerateTitle,
  animationIndex = 0,
  isDeleting = false,
  onAnimationEnd,
}: HistoryListItemProps) => {
  const handleRowClick = useCallback(() => {
    onItemClick(session, isEditing);
  }, [onItemClick, session, isEditing]);

  const handleCheckboxChange = useCallback(() => {
    onSelectionToggle(session.sessionId);
  }, [onSelectionToggle, session.sessionId]);

  const handleEditStart = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onEditStart(session.sessionId, session.title);
  }, [onEditStart, session.sessionId, session.title]);

  const handleEditSave = useCallback((e: React.MouseEvent | React.KeyboardEvent) => {
    e.stopPropagation();
    onEditSave(session.sessionId, editingTitle);
  }, [onEditSave, session.sessionId, editingTitle]);

  const handleEditCancel = useCallback((e: React.MouseEvent | React.KeyboardEvent) => {
    e.stopPropagation();
    onEditCancel();
  }, [onEditCancel]);

  const handleEditChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    onEditTitleChange(e.target.value);
  }, [onEditTitleChange]);

  const handleEditKeyDown = useCallback((e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter') {
      handleEditSave(e);
    } else if (e.key === 'Escape') {
      handleEditCancel(e);
    }
  }, [handleEditSave, handleEditCancel]);

  const handleExportJson = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onExport(session.sessionId, session.title, HISTORY_EXPORT_FORMAT.JSON);
  }, [onExport, session.sessionId, session.title]);

  const handleExportHtml = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onExport(session.sessionId, session.title, HISTORY_EXPORT_FORMAT.HTML);
  }, [onExport, session.sessionId, session.title]);

  const handleExportPdf = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onPrintPdf(session.sessionId, session.title);
  }, [onPrintPdf, session.sessionId, session.title]);

  const handleDelete = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onDelete(session.sessionId);
  }, [onDelete, session.sessionId]);

  const handleArchive = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onArchive(session.sessionId);
  }, [onArchive, session.sessionId]);

  const handleFavorite = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onFavorite(session.sessionId);
  }, [onFavorite, session.sessionId]);

  const handleCopy = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onCopySessionId(session.sessionId);
  }, [onCopySessionId, session.sessionId]);

  const handleConvertToCliSession = useCallback((e: React.MouseEvent) => {
    e.stopPropagation();
    onConvertToCliSession(session.sessionId);
  }, [onConvertToCliSession, session.sessionId]);

  const fileSize = session.fileSize ? formatFileSize(session.fileSize) : null;
  const showEntrypointBadge = session.entrypoint && session.entrypoint !== 'cli' && session.entrypoint !== 'remote';
  // Converting the session this window is still chatting in would race with the
  // SDK process appending to the jsonl file, so hide the button for it.
  const showConvertButton = !isActiveSession
    && session.entrypoint != null
    && CONVERTIBLE_ENTRYPOINTS.has(session.entrypoint);

  return (
    <div
      className={`history-item ${isSelectionMode ? 'selection-mode' : ''} ${isSelected ? 'selected' : ''} ${isDeleting ? 'deleting' : ''}`}
      style={{ '--stagger-delay': `${animationIndex * 50}ms` } as React.CSSProperties}
      onAnimationEnd={(e) => {
        if (isDeleting && e.animationName === 'slideOutRight' && onAnimationEnd) {
          onAnimationEnd(session.sessionId);
        }
      }}
      onClick={handleRowClick}
    >
      <div className="history-item-header">
        {isSelectionMode && (
          <label
            className="history-selection-checkbox-wrapper"
            onClick={stopPropagationHandler}
            title={t('history.selectSession')}
          >
            <input
              type="checkbox"
              className="history-selection-checkbox"
              checked={isSelected}
              onChange={handleCheckboxChange}
              onClick={stopPropagationHandler}
              aria-label={t('history.selectSessionWithTitle', { title: extractCommandMessageContent(session.title) })}
            />
          </label>
        )}
        <div className="history-item-title">
          {/* Provider Logo */}
          {session.provider && (
            <span
              className="history-provider-badge"
              style={PROVIDER_BADGE_STYLE}
              title={session.provider === 'claude' ? 'Claude' : 'Codex'}
            >
              <ProviderModelIcon providerId={session.provider} size={20} colored />
            </span>
          )}
          {isEditing ? (
            <div className="history-title-edit-mode" onClick={stopPropagationHandler}>
              <input
                type="text"
                className="history-title-input"
                value={editingTitle}
                onChange={handleEditChange}
                maxLength={50}
                autoFocus
                onKeyDown={handleEditKeyDown}
              />
              <button
                className="history-title-save-btn"
                onClick={handleEditSave}
                title={t('history.saveTitleButton')}
              >
                <CheckIcon size={16} />
              </button>
              <button
                className="history-title-cancel-btn"
                onClick={handleEditCancel}
                title={t('history.cancelEditButton')}
              >
                <CloseIcon size={16} />
              </button>
            </div>
          ) : (
            highlightText(extractCommandMessageContent(session.title), searchQuery)
          )}
        </div>
        <div className="history-item-time">
          {session.requiresCwdConfirmation && session.cwd && (
            <span className="history-cwd-override" title={session.cwd}>
              {t('history.executionDirectory', 'Run in')}: {session.cwd}
            </span>
          )}
          {formatTimeAgo(session.lastTimestamp, t)}
        </div>
        {!isEditing && !isSelectionMode && (
          <div className={`history-action-buttons ${session.isFavorited ? 'has-favorite' : ''}`}>
            <button
              className="history-edit-btn"
              onClick={handleEditStart}
              title={t('history.editTitle')}
              aria-label={t('history.editTitle')}
            >
              <EditIcon size={14} />
            </button>
            {onRegenerateTitle && (
              <button
                className="history-edit-btn"
                onClick={() => onRegenerateTitle(session.sessionId, session.provider)}
                title={t('history.regenerateTitle')}
                aria-label={t('history.regenerateTitle')}
              >
                <RefreshIcon size={14} />
              </button>
            )}
            <button
              className="history-export-btn"
              onClick={handleExportJson}
              title={`${t('history.exportSession')} (JSON)`}
              aria-label={`${t('history.exportSession')} (JSON)`}
            >
              <DownloadIcon size={14} />
            </button>
            <button
              className="history-export-btn"
              onClick={handleExportHtml}
              title={`${t('history.exportSession')} (HTML)`}
              aria-label={`${t('history.exportSession')} (HTML)`}
            >
              <FileCodeIcon size={14} />
            </button>
            <button
              className="history-export-btn"
              onClick={handleExportPdf}
              title={t('history.exportPdf')}
              aria-label={t('history.exportPdf')}
            >
              <FileTextIcon size={14} />
            </button>
            {canArchive && (
              <button
                className="history-archive-btn"
                onClick={handleArchive}
                title={t('history.archiveSession')}
                aria-label={t('history.archiveSession')}
              >
                <InboxIcon size={14} />
              </button>
            )}
            {canDelete && (
              <button
                className="history-delete-btn"
                onClick={handleDelete}
                title={t('history.deleteSession')}
                aria-label={t('history.deleteSession')}
              >
                <TrashIcon size={14} />
              </button>
            )}
            <button
              className={`history-favorite-btn ${session.isFavorited ? 'favorited' : ''}`}
              onClick={handleFavorite}
              title={session.isFavorited ? t('history.unfavoriteSession') : t('history.favoriteSession')}
              aria-label={session.isFavorited ? t('history.unfavoriteSession') : t('history.favoriteSession')}
            >
              {session.isFavorited ? <StarFilledIcon size={14} /> : <StarIcon size={14} />}
            </button>
          </div>
        )}
      </div>
      <div className="history-item-meta">
        <span>{isKnownHistoryMessageCount(session.messageCount)
          ? t('history.messageCount', { count: session.messageCount }) : t('history.messageCountUnknown')}</span>
        {fileSize && (
          <>
            <span className="history-meta-dot">•</span>
            <span className={fileSize.isMB ? 'history-filesize-large' : ''}>{fileSize.text}</span>
          </>
        )}
        {showEntrypointBadge && (
          <>
            <span className="history-meta-dot">•</span>
            <span
              className={`history-entrypoint-badge history-entrypoint-${session.entrypoint}`}
              title={t(`history.entrypointTooltip.${session.entrypoint}`, { defaultValue: session.entrypoint })}
            >
              {codiconToIcon(
                session.entrypoint === 'sdk-cli' ? 'codicon-symbol-namespace' :
                session.entrypoint === 'claude-vscode' ? 'codicon-extensions' :
                'codicon-debug-alt', 16
              )}
              {t(`history.entrypointLabel.${session.entrypoint}`, { defaultValue: session.entrypoint })}
            </span>
          </>
        )}
        <span className="history-meta-dot">•</span>
        <div className="history-session-id-container">
          <span
            className="history-session-id"
            title={session.sessionId}
          >
            {session.sessionId.slice(0, 8)}
          </span>
          <button
            className={`history-copy-id-btn ${isCopied ? 'copied' : ''} ${isCopyFailed ? 'failed' : ''}`}
            onClick={handleCopy}
            title={isCopied ? t('history.sessionIdCopied') : isCopyFailed ? t('history.copyFailed') : t('history.copySessionId')}
            aria-label={t('history.copySessionId')}
          >
            {isCopied ? <CheckIcon size={14} /> : isCopyFailed ? <XCircleIcon size={14} /> : <CopyIcon size={14} />}
          </button>
        </div>
        {showConvertButton && (
          <button
            className={`history-convert-btn history-convert-${session.entrypoint}`}
            onClick={handleConvertToCliSession}
            title={t('history.convertToCliSession')}
            aria-label={t('history.convertToCliSession')}
          >
            <TerminalArrowIcon size={14} />
            {t('history.convertButton')}
          </button>
        )}
      </div>
    </div>
  );
});

HistoryListItem.displayName = 'HistoryListItem';
