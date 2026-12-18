import { sendAction } from '../../bridge/typed';
import { UPSTREAM } from '../../generated/protocol';
import type { HistoryExportFormat } from '../../generated/protocol';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { HistoryData, HistorySessionSummary } from '../../types';
import VirtualList from './VirtualList';
import { copyToClipboard } from '../../utils/copyUtils';
import { HistoryListItem } from './HistoryListItem';
import { HistoryFilters } from './HistoryFilters';
import { HistoryActions } from './HistoryActions';
import ConfirmDialog from '../ConfirmDialog';
import { OrbitLoader } from '../react-bits';

// Deep search timeout (milliseconds)
const DEEP_SEARCH_TIMEOUT_MS = 30000;

const ROOT_STYLE: React.CSSProperties = {
  height: '100%',
  display: 'flex',
  flexDirection: 'column',
};

const LIST_WRAPPER_STYLE: React.CSSProperties = {
  flex: 1,
  overflow: 'hidden',
};

const CENTER_BLOCK_STYLE: React.CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'center',
};

const CENTER_BLOCK_FULL_HEIGHT_STYLE: React.CSSProperties = {
  ...CENTER_BLOCK_STYLE,
  height: '100%',
};

const EMPTY_TEXT_STYLE: React.CSSProperties = {
  textAlign: 'center',
  color: '#858585',
};

const EMPTY_ICON_STYLE: React.CSSProperties = {
  fontSize: '48px',
  marginBottom: '16px',
};

const EMPTY_HINT_STYLE: React.CSSProperties = {
  fontSize: '12px',
  marginTop: '8px',
};

interface HistoryViewProps {
  historyData: HistoryData | null;
  currentProvider?: string; // Current provider (claude or codex)
  currentSessionId?: string | null; // Active session ID; its row must not offer conversion
  onLoadSession: (sessionId: string, provider?: string, model?: string, agent?: string, cwdOverride?: string) => void;
  onDeleteSession: (sessionId: string) => void; // Delete session callback
  onDeleteSessions: (sessionIds: string[]) => void; // Batch delete sessions callback
  onArchiveSessions: (sessionIds: string[]) => void; // Batch archive sessions callback
  onExportSession: (sessionId: string, title: string, format: HistoryExportFormat) => void; // Export session callback
  onPrintSessionPdf: (sessionId: string, title: string) => void; // Print session to PDF via browser
  onToggleFavorite: (sessionId: string) => void; // Toggle favorite callback
  onUpdateTitle: (sessionId: string, newTitle: string) => void; // Update title callback
  onRegenerateTitle?: (sessionId: string, provider?: string) => void; // Regenerate AI title callback
  onConvertToCliSession: (sessionId: string) => void; // Convert sidechain session to CLI session callback
  /** Infinite-scroll prefetch: requests the next page with the loaded count as offset. */
  onLoadMore?: (loadedCount: number) => void;
}

const getComparableTimestamp = (timestamp: string | undefined) => {
  if (!timestamp) {
    return 0;
  }
  const value = new Date(timestamp).getTime();
  return Number.isNaN(value) ? 0 : value;
};

const deduplicateHistorySessions = (sessions: HistorySessionSummary[]) => {
  const deduplicated = new Map<string, HistorySessionSummary>();

  for (const session of sessions) {
    if (!session?.sessionId) {
      continue;
    }

    const existing = deduplicated.get(session.sessionId);
    if (!existing) {
      deduplicated.set(session.sessionId, session);
      continue;
    }

    const existingTs = getComparableTimestamp(existing.lastTimestamp);
    const incomingTs = getComparableTimestamp(session.lastTimestamp);
    const preferred = incomingTs >= existingTs ? session : existing;
    const fallback = preferred === session ? existing : session;

    deduplicated.set(session.sessionId, {
      ...preferred,
      title: preferred.title || fallback.title,
      messageCount: Math.max(preferred.messageCount || 0, fallback.messageCount || 0),
      isFavorited: preferred.isFavorited || fallback.isFavorited,
      favoritedAt: Math.max(preferred.favoritedAt || 0, fallback.favoritedAt || 0) || undefined,
      provider: preferred.provider || fallback.provider,
      model: preferred.model || fallback.model,
      agent: preferred.agent || fallback.agent,
      entrypoint: preferred.entrypoint || fallback.entrypoint,
    });
  }

  return Array.from(deduplicated.values());
};

const HistoryView = ({ historyData, currentProvider, currentSessionId, onLoadSession, onDeleteSession, onDeleteSessions, onArchiveSessions, onExportSession, onPrintSessionPdf, onToggleFavorite, onUpdateTitle, onRegenerateTitle, onConvertToCliSession, onLoadMore }: HistoryViewProps) => {
  const { t } = useTranslation();
  const [viewportHeight, setViewportHeight] = useState(() => window.innerHeight || 600);
  const [deletingSessionId, setDeletingSessionId] = useState<string | null>(null); // Session ID pending deletion
  const [archivingSessionId, setArchivingSessionId] = useState<string | null>(null); // Session ID pending archive
  const [pendingDirectorySession, setPendingDirectorySession] = useState<HistorySessionSummary | null>(null); // Cross-checkout match awaiting cwd confirmation
  const [convertingSessionId, setConvertingSessionId] = useState<string | null>(null); // Session ID pending conversion
  const [inputValue, setInputValue] = useState(''); // Immediate value of search input
  const [searchQuery, setSearchQuery] = useState(''); // Actual search keyword (debounced)
  const [editingSessionId, setEditingSessionId] = useState<string | null>(null); // Session ID being edited
  const [editingTitle, setEditingTitle] = useState(''); // Title content being edited
  const [isDeepSearching, setIsDeepSearching] = useState(false); // Deep search in-progress state
  const deepSearchTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null); // Deep search timeout timer
  const copyTimeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null); // Copy status timeout timer
  const [copiedSessionId, setCopiedSessionId] = useState<string | null>(null); // Track which session ID was copied
  const [copyFailedSessionId, setCopyFailedSessionId] = useState<string | null>(null); // Track which session ID copy failed
  const [isSelectionMode, setIsSelectionMode] = useState(false);
  const [selectedSessionIds, setSelectedSessionIds] = useState<Set<string>>(() => new Set());
  const [isDeletingSelected, setIsDeletingSelected] = useState(false);
  const [isArchivingSelected, setIsArchivingSelected] = useState(false);

  // Clean up all timeout timers on unmount
  useEffect(() => {
    return () => {
      if (deepSearchTimeoutRef.current) {
        clearTimeout(deepSearchTimeoutRef.current);
        deepSearchTimeoutRef.current = null;
      }
      if (copyTimeoutRef.current) {
        clearTimeout(copyTimeoutRef.current);
        copyTimeoutRef.current = null;
      }
    };
  }, []);

  useEffect(() => {
    const handleResize = () => setViewportHeight(window.innerHeight || 600);
    window.addEventListener('resize', handleResize, { passive: true });
    return () => window.removeEventListener('resize', handleResize);
  }, []);

  // Debounce: update search keyword 300ms after input stops
  useEffect(() => {
    const timer = setTimeout(() => {
      setSearchQuery(inputValue);
    }, 300);

    return () => clearTimeout(timer);
  }, [inputValue]);

  // When history data content updates, stop deep search state and clean up timeout timer.
  // Depend on stable content fields so an existing history list refresh also clears the spinner.
  useEffect(() => {
    if (historyData) {
      setIsDeepSearching(prev => {
        if (prev && deepSearchTimeoutRef.current) {
          clearTimeout(deepSearchTimeoutRef.current);
          deepSearchTimeoutRef.current = null;
        }
        return false;
      });
    }
  }, [historyData?.success, historyData?.total, historyData?.sessions]);

  // Sort and filter sessions: favorited on top (by favorite time descending), unfavorited below (original order)
  const sessions = useMemo(() => {
    const rawSessions = deduplicateHistorySessions(historyData?.sessions ?? []);

    // Search filter (case-insensitive)
    const filteredSessions = searchQuery.trim()
      ? rawSessions.filter(s =>
          s.title?.toLowerCase().includes(searchQuery.toLowerCase())
        )
      : rawSessions;

    // Separate favorited and unfavorited sessions
    const favorited = filteredSessions.filter(s => s.isFavorited);
    const unfavorited = filteredSessions.filter(s => !s.isFavorited);

    // Sort favorited sessions by favorite time descending
    favorited.sort((a, b) => (b.favoritedAt || 0) - (a.favoritedAt || 0));

    // Merge: favorited first, unfavorited after
    return [...favorited, ...unfavorited];
  }, [historyData?.sessions, searchQuery]);

  // ── Infinite-scroll prefetch (paged history) ──
  // A single in-flight page request; the guard clears when the loaded row
  // count changes (page arrived) or hasMore flips off (end of the list).
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const prevLoadedCountRef = useRef(historyData?.sessions?.length ?? 0);
  useEffect(() => {
    const loadedCount = historyData?.sessions?.length ?? 0;
    if (isLoadingMore && loadedCount !== prevLoadedCountRef.current) {
      setIsLoadingMore(false);
    }
    prevLoadedCountRef.current = loadedCount;
  }, [historyData?.sessions?.length, isLoadingMore]);

  const handleNearBottom = useCallback(() => {
    if (!onLoadMore || !historyData?.hasMore || isLoadingMore) {
      return;
    }
    setIsLoadingMore(true);
    onLoadMore(historyData?.sessions?.length ?? 0);
  }, [onLoadMore, historyData?.hasMore, historyData?.sessions?.length, isLoadingMore]);

  const infoBar = !historyData
    ? ''
    : t('history.totalSessions', {
        count: sessions.length,
        total: historyData.total ?? 0,
      });

  const canDelete = historyData?.capabilities?.canDelete === true;
  const canArchive = historyData?.capabilities?.canArchive === true;
  const selectedCount = selectedSessionIds.size;
  const allVisibleSelected = sessions.length > 0 && sessions.every(session => selectedSessionIds.has(session.sessionId));

  useEffect(() => {
    setSelectedSessionIds(prev => {
      if (prev.size === 0) {
        return prev;
      }

      const visibleSessionIds = new Set(sessions.map(session => session.sessionId));
      const next = new Set(Array.from(prev).filter(sessionId => visibleSessionIds.has(sessionId)));
      return next.size === prev.size ? prev : next;
    });
  }, [sessions]);

  const enterSelectionMode = useCallback(() => {
    setIsSelectionMode(true);
  }, []);

  const exitSelectionMode = useCallback(() => {
    setIsSelectionMode(false);
    setSelectedSessionIds(new Set());
    setIsDeletingSelected(false);
    setIsArchivingSelected(false);
  }, []);

  const toggleSessionSelection = useCallback((sessionId: string) => {
    setSelectedSessionIds(prev => {
      const next = new Set(prev);
      if (next.has(sessionId)) {
        next.delete(sessionId);
      } else {
        next.add(sessionId);
      }
      return next;
    });
  }, []);

  const toggleSelectAllVisible = useCallback(() => {
    setSelectedSessionIds(prev => {
      if (sessions.length > 0 && sessions.every(session => prev.has(session.sessionId))) {
        return new Set();
      }
      return new Set(sessions.map(session => session.sessionId));
    });
  }, [sessions]);

  const handleDeleteRequest = useCallback((sessionId: string) => {
    setDeletingSessionId(sessionId);
  }, []);

  const handleArchiveRequest = useCallback((sessionId: string) => {
    setArchivingSessionId(sessionId);
  }, []);

  const handleExportRequest = useCallback((sessionId: string, title: string, format: HistoryExportFormat) => {
    onExportSession(sessionId, title, format);
  }, [onExportSession]);

  const handlePrintPdfRequest = useCallback((sessionId: string, title: string) => {
    onPrintSessionPdf(sessionId, title);
  }, [onPrintSessionPdf]);

  const handleFavoriteRequest = useCallback((sessionId: string) => {
    onToggleFavorite(sessionId);
  }, [onToggleFavorite]);

  const confirmDelete = useCallback(() => {
    if (deletingSessionId) {
      onDeleteSession(deletingSessionId);
      setDeletingSessionId(null);
    }
  }, [deletingSessionId, onDeleteSession]);

  const confirmArchive = useCallback(() => {
    if (archivingSessionId) {
      onArchiveSessions([archivingSessionId]);
      setArchivingSessionId(null);
    }
  }, [archivingSessionId, onArchiveSessions]);

  const cancelArchive = useCallback(() => {
    setArchivingSessionId(null);
  }, []);

  const confirmDeleteSelected = useCallback(() => {
    if (selectedSessionIds.size === 0) {
      setIsDeletingSelected(false);
      return;
    }

    onDeleteSessions(Array.from(selectedSessionIds));
    exitSelectionMode();
  }, [selectedSessionIds, onDeleteSessions, exitSelectionMode]);

  const confirmArchiveSelected = useCallback(() => {
    if (selectedSessionIds.size === 0) {
      setIsArchivingSelected(false);
      return;
    }

    onArchiveSessions(Array.from(selectedSessionIds));
    exitSelectionMode();
  }, [selectedSessionIds, onArchiveSessions, exitSelectionMode]);

  const cancelDelete = useCallback(() => {
    setDeletingSessionId(null);
  }, []);

  const handleEditStart = useCallback((sessionId: string, currentTitle: string) => {
    setEditingSessionId(sessionId);
    setEditingTitle(currentTitle);
  }, []);

  const handleEditSave = useCallback((sessionId: string, title: string) => {
    const trimmedTitle = title.trim();

    if (!trimmedTitle) {
      return; // Title cannot be empty
    }

    if (trimmedTitle.length > 50) {
      return;
    }

    onUpdateTitle(sessionId, trimmedTitle);
    setEditingSessionId(null);
    setEditingTitle('');
  }, [onUpdateTitle]);

  const handleEditCancel = useCallback(() => {
    setEditingSessionId(null);
    setEditingTitle('');
  }, []);

  const handleCopySessionId = useCallback(async (sessionId: string) => {
    if (copyTimeoutRef.current) {
      clearTimeout(copyTimeoutRef.current);
      copyTimeoutRef.current = null;
    }
    const success = await copyToClipboard(sessionId);
    if (success) {
      setCopiedSessionId(sessionId);
      setCopyFailedSessionId(null);
    } else {
      setCopyFailedSessionId(sessionId);
      setCopiedSessionId(null);
    }
    copyTimeoutRef.current = setTimeout(() => {
      setCopiedSessionId(null);
      setCopyFailedSessionId(null);
      copyTimeoutRef.current = null;
    }, 2000);
  }, []);

  const handleItemClick = useCallback((session: HistorySessionSummary, isEditing: boolean) => {
    if (isSelectionMode) {
      toggleSessionSelection(session.sessionId);
      return;
    }
    if (!isEditing) {
      if (session.requiresCwdConfirmation && session.cwd) {
        // Git remote identity match from another checkout: confirm before restoring,
        // so the session loads under its original directory.
        setPendingDirectorySession(session);
        return;
      }
      onLoadSession(session.sessionId, session.provider, session.model, session.agent);
    }
  }, [isSelectionMode, toggleSessionSelection, onLoadSession]);

  const confirmDirectorySession = useCallback(() => {
    if (pendingDirectorySession) {
      onLoadSession(pendingDirectorySession.sessionId, pendingDirectorySession.provider,
        pendingDirectorySession.model, pendingDirectorySession.agent, pendingDirectorySession.cwd);
      setPendingDirectorySession(null);
    }
  }, [pendingDirectorySession, onLoadSession]);

  const handleDeepSearch = useCallback(() => {
    setIsDeepSearching(prev => {
      if (prev) return prev;
      sendAction(UPSTREAM.DEEP_SEARCH_HISTORY, currentProvider || 'claude');

      if (deepSearchTimeoutRef.current) {
        clearTimeout(deepSearchTimeoutRef.current);
      }

      deepSearchTimeoutRef.current = setTimeout(() => {
        setIsDeepSearching(false);
        deepSearchTimeoutRef.current = null;
      }, DEEP_SEARCH_TIMEOUT_MS);
      return true;
    });
  }, [currentProvider]);

  const handleConvertRequest = useCallback((sessionId: string) => {
    setConvertingSessionId(sessionId);
  }, []);

  const confirmConvert = useCallback(() => {
    if (convertingSessionId) {
      onConvertToCliSession(convertingSessionId);
      setConvertingSessionId(null);
    }
  }, [convertingSessionId, onConvertToCliSession]);

  const cancelConvert = useCallback(() => {
    setConvertingSessionId(null);
  }, []);

  const handleInputChange = useCallback((e: React.ChangeEvent<HTMLInputElement>) => {
    setInputValue(e.target.value);
  }, []);

  const handleStartDeleteSelected = useCallback(() => {
    setIsDeletingSelected(true);
  }, []);

  const handleCancelDeleteSelected = useCallback(() => {
    setIsDeletingSelected(false);
  }, []);

  const handleStartArchiveSelected = useCallback(() => {
    setIsArchivingSelected(true);
  }, []);

  const handleCancelArchiveSelected = useCallback(() => {
    setIsArchivingSelected(false);
  }, []);

  if (!historyData) {
    return (
      <div className="messages-container" style={CENTER_BLOCK_STYLE}>
        <div style={EMPTY_TEXT_STYLE}>
          <div style={{ margin: '0 auto 16px' }}>
            <OrbitLoader size={48} duration={1} />
          </div>
          <div>{t('history.loading')}</div>
        </div>
      </div>
    );
  }

  if (!historyData.success) {
    return (
      <div className="messages-container" style={CENTER_BLOCK_STYLE}>
        <div style={EMPTY_TEXT_STYLE}>
          <div style={EMPTY_ICON_STYLE}>⚠️</div>
          <div>{historyData.error ?? t('history.loadFailed')}</div>
        </div>
      </div>
    );
  }

  // Render empty state (no search results or no sessions)
  const renderEmptyState = () => {
    // If search returned no results
    if (searchQuery.trim() && sessions.length === 0) {
      return (
        <div className="messages-container" style={CENTER_BLOCK_FULL_HEIGHT_STYLE}>
          <div style={EMPTY_TEXT_STYLE}>
            <div style={EMPTY_ICON_STYLE}>🔍</div>
            <div>{t('history.noSearchResults')}</div>
            <div style={EMPTY_HINT_STYLE}>{t('history.tryOtherKeywords')}</div>
          </div>
        </div>
      );
    }

    // If there are no sessions at all
    if (!searchQuery.trim() && sessions.length === 0) {
      return (
        <div className="messages-container" style={CENTER_BLOCK_FULL_HEIGHT_STYLE}>
          <div style={EMPTY_TEXT_STYLE}>
            <div style={EMPTY_ICON_STYLE}>📭</div>
            <div>{t('history.noSessions')}</div>
            <div style={EMPTY_HINT_STYLE}>{t('history.noSessionsDesc')}</div>
          </div>
        </div>
      );
    }

    return null;
  };

  const renderHistoryItem = (session: HistorySessionSummary, index: number) => (
    <HistoryListItem
      key={`${session.sessionId}-${session.lastTimestamp ?? '0'}`}
      session={session}
      isEditing={editingSessionId === session.sessionId}
      isSelected={selectedSessionIds.has(session.sessionId)}
      isSelectionMode={isSelectionMode}
      isCopied={copiedSessionId === session.sessionId}
      isCopyFailed={copyFailedSessionId === session.sessionId}
      isActiveSession={currentSessionId === session.sessionId}
      editingTitle={editingSessionId === session.sessionId ? editingTitle : ''}
      searchQuery={searchQuery}
      t={t}
      onItemClick={handleItemClick}
      onSelectionToggle={toggleSessionSelection}
      onEditStart={handleEditStart}
      onEditSave={handleEditSave}
      onEditCancel={handleEditCancel}
      onEditTitleChange={setEditingTitle}
      canDelete={canDelete}
      canArchive={canArchive}
      onExport={handleExportRequest}
      onPrintPdf={handlePrintPdfRequest}
      onDelete={handleDeleteRequest}
      onArchive={handleArchiveRequest}
      onFavorite={handleFavoriteRequest}
      onCopySessionId={handleCopySessionId}
      onConvertToCliSession={handleConvertRequest}
      onRegenerateTitle={onRegenerateTitle}
      animationIndex={index}
    />
  );

  const listHeight = Math.max(240, viewportHeight - 118);

  return (
    <div style={ROOT_STYLE}>
      <div className="history-header">
        <div className="history-header-main">
          {isSelectionMode ? (
            <div className="history-selection-summary">
              {t('history.selectedSessions', { count: selectedCount })}
            </div>
          ) : (
            <div className="history-info">{infoBar}</div>
          )}
          <HistoryActions
            isSelectionMode={isSelectionMode}
            selectedCount={selectedCount}
            visibleCount={sessions.length}
            allVisibleSelected={allVisibleSelected}
            isDeepSearching={isDeepSearching}
            canDelete={canDelete}
            canArchive={canArchive}
            t={t}
            onEnterSelectionMode={enterSelectionMode}
            onExitSelectionMode={exitSelectionMode}
            onToggleSelectAllVisible={toggleSelectAllVisible}
            onStartDeleteSelected={handleStartDeleteSelected}
            onStartArchiveSelected={handleStartArchiveSelected}
            onDeepSearch={handleDeepSearch}
          />
        </div>
        {!isSelectionMode && (
          <HistoryFilters
            inputValue={inputValue}
            onInputChange={handleInputChange}
            t={t}
          />
        )}
        </div>
      <div style={LIST_WRAPPER_STYLE}>
        {sessions.length > 0 ? (
          <VirtualList
            items={sessions}
            itemHeight={78}
            height={listHeight}
            renderItem={renderHistoryItem}
            getItemKey={(session) => `${session.sessionId}-${session.lastTimestamp ?? '0'}`}
            className="messages-container"
            onNearBottom={handleNearBottom}
          />
        ) : (
          renderEmptyState()
        )}
      </div>

      {/* Cross-checkout directory confirmation (Git remote identity match) */}
      <ConfirmDialog
        isOpen={!!pendingDirectorySession}
        title={t('history.confirmDirectoryTitle')}
        message={t('history.confirmDirectoryMessage')}
        confirmText={t('common.confirm')}
        cancelText={t('common.cancel')}
        onConfirm={confirmDirectorySession}
        onCancel={() => setPendingDirectorySession(null)}
      >
        <code style={{ overflowWrap: 'anywhere' }}>{pendingDirectorySession?.cwd}</code>
      </ConfirmDialog>

      {/* Delete confirmation dialog */}
      <ConfirmDialog
        isOpen={!!deletingSessionId}
        title={t('history.confirmDelete')}
        message={t('history.deleteMessage')}
        confirmText={t('common.delete')}
        cancelText={t('common.cancel')}
        onConfirm={confirmDelete}
        onCancel={cancelDelete}
      />

      <ConfirmDialog
        isOpen={!!archivingSessionId}
        title={t('history.confirmArchive')}
        message={t('history.archiveMessage')}
        confirmText={t('history.archiveSession')}
        cancelText={t('common.cancel')}
        onConfirm={confirmArchive}
        onCancel={cancelArchive}
      />

      {/* Convert to CLI confirmation dialog */}
      <ConfirmDialog
        isOpen={!!convertingSessionId}
        title={t('history.confirmConvert')}
        message={t('history.convertConfirmMessage')}
        confirmText={t('history.convertButton')}
        cancelText={t('common.cancel')}
        onConfirm={confirmConvert}
        onCancel={cancelConvert}
      />

      {/* Delete selected confirmation dialog */}
      <ConfirmDialog
        isOpen={isDeletingSelected}
        title={t('history.confirmDeleteSelected')}
        message={t('history.deleteSelectedMessage', { count: selectedCount })}
        confirmText={t('common.delete')}
        cancelText={t('common.cancel')}
        onConfirm={confirmDeleteSelected}
        onCancel={handleCancelDeleteSelected}
      />

      <ConfirmDialog
        isOpen={isArchivingSelected}
        title={t('history.confirmArchiveSelected')}
        message={t('history.archiveSelectedMessage', { count: selectedCount })}
        confirmText={t('history.archiveSelected')}
        cancelText={t('common.cancel')}
        onConfirm={confirmArchiveSelected}
        onCancel={handleCancelArchiveSelected}
      />
    </div>
  );
};

export default HistoryView;
