import { sendAction } from './bridge/typed';
import { UPSTREAM } from './generated/protocol';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AnimatePresence } from 'motion/react';
import HistoryView from './components/history/HistoryView';
import SettingsView from './components/settings';
import { preloadSlashCommands, forceRefreshPrompts } from './components/ChatInputBox/providers';
import {
  useScrollBehavior,
  useSessionManagement,
  useStreamingMessages,
  useWindowCallbacks,
  useRewindHandlers,
  useHistoryLoader,
  requestHistoryPage,
  useMessageQueue,
  useThemeInit,
  useContextActions,
  useMessageProcessing,
  useMessageSender,
  useLocalSlashCommands,
  useModelProviderState,
  useChatComputations,
  useAvatarConfig,
} from './hooks';
import { applyDiffTheme, getStoredDiffTheme } from './utils/diffTheme';
import { expandQuoteTokens, restoreQuotes } from './components/ChatInputBox/utils/quoteRegistry';
import { closeSideQuestion } from './utils/sideQuestionStore';
import type { QueuedMessageContext } from './hooks/useMessageQueue';
import type { Attachment, ChatInputBoxHandle, PermissionMode } from './components/ChatInputBox/types';
import { ChatHeader } from './components/ChatHeader';
import { ChatScreen } from './components/ChatScreen';
import { SessionCapabilitiesDrawer } from './components/SessionCapabilitiesDrawer';
import { AnimatedView } from './components/AnimatedView';
import type { MessageListRevealHandle } from './components/ConversationSearch/types';
import { ModelProviderProvider } from './contexts/ModelProviderContext';
import { useSubagentContextValues, useSetTaskEvents } from './contexts/SubagentContext';
import { useMessages } from './contexts/MessagesContext';
import { useSession } from './contexts/SessionContext';
import { useSessionCapabilities } from './hooks/useSessionCapabilities';
import { steerQueuedMessage } from './hooks/steerBridge';
import type { ClaudeMessage } from './types';
import { useUIState } from './contexts/UIStateContext';
import { useDialogs } from './contexts/DialogContext';
import { AppDialogs } from './components/AppDialogs';
import { DEFAULT_PERMISSION_DIALOG_TIMEOUT_SECONDS } from './utils/permissionDialogTimeout';
import { collectTaskEventsFromMessages } from './utils/taskNotificationMessage';
import {
  getDetailedOutputEnabled,
  setDetailedOutputEnabled,
} from './utils/detailedOutputPreference';

const App = () => {
  const { t } = useTranslation();

  // ── Dialog management (extracted to DialogContext, stage 4 of TASK-P1-01) ──
  // Open* / set* are still needed by hooks (useWindowCallbacks, useRewindHandlers).
  // Display state (permissionDialogOpen / askUserQuestionDialogOpen / etc.) is
  // consumed directly inside <AppDialogs> via useDialogs().
  const {
    openPermissionDialog,
    openAskUserQuestionDialog,
    openPlanApprovalDialog,
    openContextUsageDialog,
    updateContextUsageData,
    closeContextUsageDialog,
    setRewindDialogOpen,
    setCurrentRewindRequest,
    isRewinding,
    setIsRewinding,
    setRewindSelectDialogOpen,
  } = useDialogs();

  // ── Messages flow state (extracted to MessagesContext, stage 1 of TASK-P1-01) ──
  // Display state (loadingStartTime / isThinking) is consumed inside <ChatScreen>.
  const {
    messages,
    setMessages,
    subagentHistories,
    setSubagentHistories,
    setStatus,
    loading,
    setLoading,
    setLoadingStartTime,
    setQueueDisplayState,
    setQueueAheadCount,
    setIsThinking,
    streamingActive,
    setStreamingActive,
  } = useMessages();

  // ── Session state (extracted to SessionContext, stage 2 of TASK-P1-01) ──
  const {
    currentSessionId,
    setCurrentSessionId,
    customSessionTitle,
    setCustomSessionTitle,
    historyData,
    setHistoryData,
    currentSessionIdRef,
    customSessionTitleRef,
  } = useSession();

  // ── UI state (extracted to UIStateContext, stage 3 of TASK-P1-01) ──
  // Dialog visibility (addModelDialog / changelog) is consumed inside AppDialogs.
  const {
    currentView,
    setCurrentView,
    settingsInitialTab,
    setSettingsInitialTab,
    setSettingsProviderSubTab,
    addToast,
    clearToasts,
    setContextInfo,
    searchOpen,
    setSearchOpen,
    setDraftInput,
  } = useUIState();

  // ── Permission dialog timeout (synced with backend config) ──
  // C5:默认值现由 generated 产出(literal 300 as const);state 显式 number,允许后续 setState 任意秒数。
  const [permissionDialogTimeoutSeconds, setPermissionDialogTimeoutSeconds] = useState<number>(
    DEFAULT_PERMISSION_DIALOG_TIMEOUT_SECONDS,
  );
  const [detailedOutputEnabled, setDetailedOutputEnabledState] = useState<boolean>(() =>
    getDetailedOutputEnabled(),
  );
  const handleDetailedOutputEnabledChange = useCallback((enabled: boolean) => {
    setDetailedOutputEnabledState(enabled);
    setDetailedOutputEnabled(enabled);
  }, []);

  // ── Local refs (don't trigger re-render, kept in App.tsx) ──
  const isFirstMountRef = useRef(true);
  const chatInputRef = useRef<ChatInputBoxHandle>(null);

  // StatusPanel collapse state — kept in App.tsx because forceStatusUpdate is
  // intentionally local: a tiny re-render trigger paired with userCollapsedRef.
  const userCollapsedRef = useRef(false);
  const [, forceStatusUpdate] = useState(0);

  // Message anchor node registry for anchor rail navigation
  const messageNodeMapRef = useRef<Map<string, HTMLDivElement>>(new Map());
  const [anchorCollapsedCount, setAnchorCollapsedCount] = useState(0);
  const handleMessageNodeRef = useCallback((id: string, node: HTMLDivElement | null) => {
    if (node) {
      messageNodeMapRef.current.set(id, node);
    } else {
      messageNodeMapRef.current.delete(id);
    }
  }, []);

  // Imperative handle for the in-page search panel to expand collapsed earlier messages.
  const messageListRef = useRef<MessageListRevealHandle | null>(null);

  // ── Theme & context actions ──
  useThemeInit();
  useContextActions();

  const {
    avatarConfig,
    setAssistantAvatarSelection,
    setUserAvatarSelection,
    uploadAssistantAvatar,
    uploadUserAvatar,
  } = useAvatarConfig();

  // Apply diff theme on app startup so diff styles work before opening Settings.
  useEffect(() => {
    const ideTheme = window.__INITIAL_IDE_THEME__ ?? null;
    applyDiffTheme(getStoredDiffTheme(), ideTheme);
  }, []);

  // ── Scroll behavior ──
  const {
    messagesContainerRef,
    messagesEndRef,
    inputAreaRef,
    isUserAtBottomRef,
    isAutoScrollingRef,
    userPausedRef,
  } = useScrollBehavior({ currentView, messages, loading, streamingActive });

  // ── Streaming messages ──
  const {
    streamingContentRef,
    streamingThinkingRef,
    isStreamingRef,
    useBackendStreamingRenderRef,
    streamingMessageIndexRef,
    contentUpdateTimeoutRef,
    thinkingUpdateTimeoutRef,
    lastContentUpdateRef,
    lastThinkingUpdateRef,
    autoExpandedThinkingKeysRef,
    streamingTurnIdRef,
    turnIdCounterRef,
    findLastAssistantIndex,
    extractRawBlocks,
    getOrCreateStreamingAssistantIndex,
    patchAssistantForStreaming,
  } = useStreamingMessages();

  // (Toast helpers moved to UIStateContext)

  // ── Model/Provider state ──
  const {
    currentProvider,
    selectedModel,
    selectedModelIdentifier,
    permissionMode,
    selectedAgent,
    currentProviderRef,
    activeProviderConfig,
    reasoningEffort,
    streamingEnabledSetting,
    showThinkingEnabledSetting,
    sendShortcut,
    autoOpenFileEnabled,
    longContextEnabled,
    usagePercentage,
    usageUsedTokens,
    usageMaxTokens,
    tokenDetail,
    setCurrentProvider,
    setPermissionMode,
    setClaudePermissionMode,
    setCodexPermissionMode,
    setSelectedClaudeModel,
    setSelectedCodexModel,
    setSelectedOpenCodeModel,
    setProviderConfigVersion,
    setActiveProviderConfig,
    setStreamingEnabledSetting,
    setShowThinkingEnabledSetting,
    setSendShortcut,
    setAutoOpenFileEnabled,
    setSelectedAgent,
    setUsagePercentage,
    setUsageUsedTokens,
    setUsageMaxTokens,
    setTokenDetail,
    syncActiveProviderModelMapping,
    handleModeSelect,
    handleModelSelect,
    handleProviderSelect,
    handleReasoningChange,
    handleAgentSelect,
    handleStreamingEnabledChange,
    handleShowThinkingEnabledChange,
    handleSendShortcutChange,
    handleAutoOpenFileEnabledChange,
    handleLongContextChange,
    dshPreset,
    handleDshPresetChange,
  } = useModelProviderState({ addToast, t });

  // ── Global drag event interception ──
  useEffect(() => {
    const preventExternalDrop = (e: DragEvent) => {
      const types = Array.from(e.dataTransfer?.types ?? []);
      const isExternalDrop = types.includes('Files') || types.includes('text/uri-list');
      if (!isExternalDrop) return;
      e.preventDefault();
      e.stopPropagation();
    };
    document.addEventListener('dragover', preventExternalDrop);
    document.addEventListener('drop', preventExternalDrop);
    document.addEventListener('dragenter', preventExternalDrop);
    return () => {
      document.removeEventListener('dragover', preventExternalDrop);
      document.removeEventListener('drop', preventExternalDrop);
      document.removeEventListener('dragenter', preventExternalDrop);
    };
  }, []);

  // ── Close in-conversation search panel when navigating away from chat ──
  // Split from the hotkey effect below so that toggling `searchOpen` does
  // NOT rebind the global keydown listener every time the panel opens/closes.
  useEffect(() => {
    if (currentView !== 'chat' && searchOpen) {
      setSearchOpen(false);
    }
  }, [currentView, searchOpen, setSearchOpen]);

  // ── In-conversation search hotkey (Cmd+F on macOS, Ctrl+F elsewhere) ──
  // Only active in chat view. Settings / history use their own search
  // (HistoryFilters) or none at all — we deliberately let the platform
  // handle Cmd+F there.
  //
  // We deliberately listen for ONLY the platform-appropriate modifier:
  // macOS users use Ctrl+F as the Emacs-style "forward-char" cursor move,
  // so we MUST NOT capture Ctrl+F on macOS. This is a real regression
  // surfaced by code review.
  //
  // Platform detection prefers `navigator.userAgentData.platform` (modern,
  // non-deprecated) and falls back to `userAgent` string sniffing for
  // JCEF / older Chromium where userAgentData may be unavailable.
  // `navigator.platform` is intentionally NOT used — it is deprecated and
  // returns inconsistent values inside JCEF.
  useEffect(() => {
    if (currentView !== 'chat') return;
    const isMac = (() => {
      if (typeof navigator === 'undefined') return false;
      const uaData = (
        navigator as Navigator & {
          userAgentData?: { platform?: string };
        }
      ).userAgentData;
      const platform = uaData?.platform ?? navigator.userAgent ?? '';
      return /mac|iphone|ipad|ipod/i.test(platform);
    })();
    const handler = (e: KeyboardEvent) => {
      const key = e.key;
      if (key !== 'f' && key !== 'F') return;
      const isFind = isMac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey;
      if (!isFind) return;
      // Don't fight IME composition.
      if (e.isComposing) return;
      e.preventDefault();
      e.stopPropagation();
      setSearchOpen(true);
    };
    document.addEventListener('keydown', handler, true);
    return () => document.removeEventListener('keydown', handler, true);
    // setSearchOpen is a stable useState setter; intentionally omitted from
    // deps so we don't rebind the global listener on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentView]);

  // ── Slash command preloading ──
  useEffect(() => {
    preloadSlashCommands();
    forceRefreshPrompts();
    const retryTimer = setTimeout(() => {
      forceRefreshPrompts();
    }, 1000);
    return () => clearTimeout(retryTimer);
  }, []);

  useEffect(() => {
    if (isFirstMountRef.current) {
      isFirstMountRef.current = false;
      return;
    }
    if (currentView === 'chat') {
      forceRefreshPrompts();
    }
  }, [currentView]);

  // Ref indirection for the message-queue clear callback: useSessionManagement
  // and useWindowCallbacks consume it before useMessageQueue (below) creates
  // the actual clearQueue function, so they resolve through this ref at call time.
  const clearQueuedMessagesRef = useRef<(() => void) | null>(null);
  const passClearQueuedMessages = useCallback(() => {
    clearQueuedMessagesRef.current?.();
  }, []);

  // ── Session management ──
  const {
    showNewSessionConfirm,
    showInterruptConfirm,
    suppressNextStatusToastRef,
    createNewSession,
    forceCreateNewSession,
    createNewSessionWithProvider,
    handleConfirmNewSession,
    handleCancelNewSession,
    handleConfirmInterrupt,
    handleCancelInterrupt,
    loadHistorySession,
    deleteHistorySession,
    deleteHistorySessions,
    archiveHistorySessions,
    exportHistorySession,
    printSessionPdf,
    toggleFavoriteSession,
    updateHistoryTitle,
    regenerateHistoryTitle,
    applyHistoryTitleLocal,
    handleHistoryArchiveResult,
    convertToCliSession,
  } = useSessionManagement({
    messages,
    loading,
    historyData,
    currentSessionId,
    setHistoryData,
    setMessages,
    setCurrentView,
    setCurrentSessionId,
    setCustomSessionTitle,
    setUsagePercentage,
    setUsageUsedTokens,
    setUsageMaxTokens,
    setTokenDetail,
    setStatus,
    setLoading,
    setIsThinking,
    setStreamingActive,
    clearToasts,
    addToast,
    t,
    clearQueuedMessages: passClearQueuedMessages,
  });

  useHistoryLoader({ currentView, currentProvider });

  const sessionCapabilities = useSessionCapabilities(currentSessionId, currentProvider);
  const [sessionCapabilitiesOpen, setSessionCapabilitiesOpen] = useState(false);
  const capabilitiesTriggerRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (currentView !== 'chat') setSessionCapabilitiesOpen(false);
  }, [currentView]);

  // A /btw side-question panel is bound to the session it was opened in;
  // switching sessions or providers clears its turns (they belong to the
  // previous context and their one-shot answers are not reproducible).
  useEffect(() => {
    closeSideQuestion();
  }, [currentSessionId, currentProvider]);

  // ── Window callbacks (bridge communication) ──
  const setTaskEvents = useSetTaskEvents();
  useWindowCallbacks({
    t,
    addToast,
    clearToasts,
    clearQueuedMessages: passClearQueuedMessages,
    setMessages,
    setStatus,
    setLoading,
    setLoadingStartTime,
    setQueueDisplayState,
    setQueueAheadCount,
    setIsThinking,
    setStreamingActive,
    setHistoryData,
    setCurrentSessionId,
    setUsagePercentage,
    setUsageUsedTokens,
    setUsageMaxTokens,
    setTokenDetail,
    setCurrentProvider,
    setPermissionMode,
    setClaudePermissionMode,
    setCodexPermissionMode,
    setSelectedClaudeModel,
    setSelectedCodexModel,
    setSelectedOpenCodeModel,
    setProviderConfigVersion,
    setActiveProviderConfig,
    setStreamingEnabledSetting,
    setShowThinkingEnabledSetting,
    setSendShortcut,
    setAutoOpenFileEnabled,
    setIsRewinding,
    setRewindDialogOpen,
    setCurrentRewindRequest,
    setContextInfo,
    setSelectedAgent,
    setSubagentHistories,
    setTaskEvents,
    currentProviderRef,
    messagesContainerRef,
    isUserAtBottomRef,
    userPausedRef,
    suppressNextStatusToastRef,
    streamingContentRef,
    streamingThinkingRef,
    isStreamingRef,
    useBackendStreamingRenderRef,
    autoExpandedThinkingKeysRef,
    streamingMessageIndexRef,
    streamingTurnIdRef,
    turnIdCounterRef,
    lastContentUpdateRef,
    contentUpdateTimeoutRef,
    lastThinkingUpdateRef,
    thinkingUpdateTimeoutRef,
    findLastAssistantIndex,
    extractRawBlocks,
    getOrCreateStreamingAssistantIndex,
    patchAssistantForStreaming,
    syncActiveProviderModelMapping,
    openPermissionDialog,
    openAskUserQuestionDialog,
    openPlanApprovalDialog,
    openContextUsageDialog,
    updateContextUsageData,
    closeContextUsageDialog,
    customSessionTitleRef,
    currentSessionIdRef,
    updateHistoryTitle,
    applyHistoryTitleLocal,
    handleHistoryArchiveResult,
    setCustomSessionTitle,
    setPermissionDialogTimeoutSeconds,
  });

  // ── Recover taskEvents from task-notification user messages ──
  // Recent Claude Code delivers a background agent's terminal report as a
  // <task-notification> XML inside a plain user message instead of as a
  // task_notification event. The live path (window.onTaskEvent →
  // setTaskEvents) covers the happy path; this effect recovers events that path
  // missed — both on history replay (no live stream) and when a live stream
  // skips the terminal event. Derived entries never overwrite ones already set
  // live by a real task event, and a no-op bailout avoids a state churn rerender
  // when no new event is found.
  useEffect(() => {
    const derived = collectTaskEventsFromMessages(messages);
    if (Object.keys(derived).length === 0) return;
    setTaskEvents((prev) => {
      let changed = false;
      const next: typeof prev = { ...prev };
      for (const [id, event] of Object.entries(derived)) {
        if (!prev[id]) {
          next[id] = event;
          changed = true;
        }
      }
      return changed ? next : prev;
    });
  }, [messages, setTaskEvents]);

  // ── Message processing ──
  const { getMessageText, getContentBlocks, mergedMessages, sentAttachmentsRef } =
    useMessageProcessing({ messages, currentSessionId, t });

  // ── Message sender ──
  // Wrap handleProviderSelect to also clear messages and input (like creating a new session)
  const wrappedHandleProviderSelect = useCallback(
    (providerId: string) => {
      chatInputRef.current?.clear();
      // 走带确认的路径:已有对话/loading 时弹确认,避免误切供应商直接清空会话不可撤回。
      // handleProviderSelect(切前端 provider state + 下行 SET_SESSION_*)放进 onConfirmedExec,
      // 仅确认后(或无需确认的直接执行分支)才调用 → 取消时 provider state 完全不变。
      createNewSessionWithProvider(providerId, () => handleProviderSelect(providerId));
    },
    [createNewSessionWithProvider, handleProviderSelect],
  );

  const {
    handleSubmit: hookHandleSubmit,
    executeMessage,
    interruptSession,
  } = useMessageSender({
    t,
    addToast,
    currentProvider,
    selectedModel,
    permissionMode,
    dshPreset,
    selectedAgent,
    sentAttachmentsRef,
    chatInputRef,
    messagesContainerRef,
    isUserAtBottomRef,
    userPausedRef,
    isStreamingRef,
    setMessages,
    setLoading,
    setLoadingStartTime,
    setStreamingActive,
  });

  // ── Plugin-local slash commands (/clear /resume /plan /context /model /help) ──
  // Which commands are local is decided by the backend (SlashCommandRegistry
  // annotates the command payload with localAction); this hook only executes the
  // matching UI action. Commands without localAction fall through to the CLI.
  const { tryExecuteLocalCommand } = useLocalSlashCommands({
    t,
    addToast,
    selectedModel,
    chatInputRef,
    setMessages,
    setCurrentView,
    forceCreateNewSession,
    handleModeSelect,
    longContextEnabled,
    openContextUsageDialog,
    closeContextUsageDialog,
  });

  // ── Message queue ──
  const {
    queue: messageQueue,
    enqueue: enqueueMessage,
    dequeue: dequeueMessage,
    clearQueue: clearQueuedMessages,
    reorder: reorderMessage,
    recovery: queueRecovery,
  } = useMessageQueue({
    isLoading: loading,
    onExecute: executeMessage,
    // Session transitions already clear the queue and bump the session id, so
    // the scope change alone re-binds the backup to the reopened session.
    recoveryScope: { provider: currentProvider, sessionId: currentSessionId ?? null, transitioning: false },
  });
  clearQueuedMessagesRef.current = clearQueuedMessages;

  // handleSubmit with queue support (local slash commands bypass the loading queue)
  const handleSubmit = useCallback(    (content: string, attachments?: Attachment[], context?: QueuedMessageContext) => {
      const text = content.replace(/[\u200B-\u200D\uFEFF]/g, '').trim();
      const hasAttachments = Array.isArray(attachments) && attachments.length > 0;
      if (!text && !hasAttachments) return;
      // Slash commands: resolve backend-annotated local commands first — they
      // execute immediately, even while loading. Pass-through commands (e.g.
      // /compact) follow the normal queue path.
      if (text.startsWith('/')) {
        void tryExecuteLocalCommand(text).then((handled) => {
          if (handled) return;
          if (loading) {
            enqueueMessage(content, attachments, context);
            return;
          }
          hookHandleSubmit(content, attachments);
        });
        return;
      }
      // If loading, add to queue
      if (loading) {
        enqueueMessage(content, attachments, context);
        return;
      }
      hookHandleSubmit(content, attachments);
    },
    [loading, enqueueMessage, hookHandleSubmit, tryExecuteLocalCommand],
  );

  // Edit a queued message: take it out of the queue and restore it into the
  // input draft (merged after any existing draft, never overwriting it).
  // Attachments re-enter the input via the imperative addAttachments handle;
  // quotes re-register so their tokens render as chips again, and file
  // references re-register so their `@displayPath` text renders as chips too.
  const handleEditQueuedMessage = useCallback((id: string) => {
    const item = messageQueue.find(queued => queued.id === id);
    if (!item) return;
    dequeueMessage(id);
    if (item.attachments && item.attachments.length > 0) {
      chatInputRef.current?.addAttachments(item.attachments);
    }
    if (item.quotes) {
      restoreQuotes(item.quotes);
    }
    if (item.fileReferences) {
      chatInputRef.current?.applyFileTags(
        Object.entries(item.fileReferences).map(([displayPath, absolutePath]) => ({ displayPath, absolutePath }))
      );
    }
    const hadDraft = Boolean(chatInputRef.current?.getValue()?.trim());
    setDraftInput(prev => (prev && prev.trim() ? prev + '\n' + item.content : item.content));
    chatInputRef.current?.focus();
    if (addToast) {
      addToast(t(hadDraft ? 'chat.queue.mergedIntoDraft' : 'chat.queue.edit'), 'info');
    }
  }, [messageQueue, dequeueMessage, setDraftInput, chatInputRef, addToast, t]);

  // Send a queued message now: move it to the head of the queue and interrupt
  // any active turn; the idle dispatch effect picks it up as soon as loading
  // clears, making it the next message to execute.
  const handleSendQueuedMessage = useCallback((id: string) => {
    if (!messageQueue.some(queued => queued.id === id)) return;
    reorderMessage([id]);
    if (loading) {
      interruptSession();
    }
  }, [messageQueue, reorderMessage, loading, interruptSession]);

  // Steer a queued message into the running turn (B1 mid-turn injection). The
  // 'steered' settlement dequeues the row and drops a user line into the
  // transcript (the CLI has already absorbed it into its session history);
  // anything else keeps the row queued with a toast.
  const handleSteerQueuedMessage = useCallback((id: string) => {
    const item = messageQueue.find(queued => queued.id === id);
    if (!item) return;
    // Same text construction as the dispatch path: re-register the queued
    // quotes so their tokens resolve, then expand them into blockquotes.
    // Sending the raw token text would leak PUA tokens to the CLI.
    restoreQuotes(item.quotes);
    const steeredText = expandQuoteTokens(item.content);
    void steerQueuedMessage(steeredText).then((result) => {
      if (result.status === 'steered') {
        dequeueMessage(id);
        const steeredRow: ClaudeMessage = {
          type: 'user',
          content: steeredText,
          timestamp: new Date().toISOString(),
        };
        setMessages(prev => [...prev, steeredRow]);
        if (addToast) {
          addToast(t('chat.queue.steered'), 'success');
        }
      } else if (addToast) {
        addToast(t(result.status === 'rejected'
          ? 'chat.queue.steerUnavailable'
          : 'chat.queue.steerFailed'), 'warning');
      }
    });
  }, [messageQueue, dequeueMessage, setMessages, addToast, t]);

  // Pager navigation for the paged history list: a 1-based page maps to the
  // backend slice offset (page - 1) * pageSize.
  const handleLoadHistoryPage = useCallback((page: number, pageSize: number) => {
    requestHistoryPage(currentProvider, (page - 1) * pageSize, pageSize);
  }, [currentProvider]);

  // ── Chat-view computations (stage 5 of TASK-P1-01) ──
  const {
    findToolResult,
    getToolResultRaw,
    fileChangeMgmt,
    filteredFileChanges,
    subagents,
    globalTodos,
    rewindableMessages,
    sessionTitle,
  } = useChatComputations({
    t,
    messages,
    mergedMessages,
    customSessionTitle,
    streamingActive,
    currentProvider,
    currentSessionId,
    currentSessionIdRef,
    getMessageText,
    getContentBlocks,
  });

  const { handleUndoFile, handleDiscardAll: handleDiscardAllRaw, handleKeepAll } = fileChangeMgmt;
  const onDiscardAll = useCallback(() => {
    handleDiscardAllRaw(filteredFileChanges);
  }, [handleDiscardAllRaw, filteredFileChanges]);

  // Stabilize context value references for SubagentContext consumers.
  const { subagentHistoryCtxValue, sessionIdCtxValue } = useSubagentContextValues(
    subagentHistories,
    currentSessionId,
    currentProvider,
  );

  const handleNavigateToProviderSettings = useCallback(() => {
    setSettingsInitialTab('providers');
    setCurrentView('settings');
  }, [setSettingsInitialTab, setCurrentView]);

  // ── Rewind handlers ──
  const {
    handleRewindConfirm,
    handleRewindCancel,
    handleOpenRewindSelectDialog,
    handleRewindSelect,
    handleRewindSelectCancel,
  } = useRewindHandlers({
    t,
    addToast,
    currentSessionId,
    mergedMessages,
    getMessageText,
    setCurrentRewindRequest,
    setRewindDialogOpen,
    setRewindSelectDialogOpen,
    setIsRewinding,
    isRewinding,
  });

  const statusPanelExpanded = !userCollapsedRef.current;

  // ── Render ──
  return (
    <>
      <ChatHeader
        currentView={currentView}
        sessionTitle={sessionTitle}
        t={t}
        onBack={() => setCurrentView('chat')}
        onNewSession={createNewSession}
        onNewTab={() => sendAction(UPSTREAM.CREATE_NEW_TAB)}
        onHistory={() => setCurrentView('history')}
        onSettings={() => {
          setSettingsInitialTab(undefined);
          setSettingsProviderSubTab(undefined);
          setCurrentView('settings');
        }}
        onOpenSearch={() => setSearchOpen(true)}
        titleEditable
        onOpenCapabilities={() => setSessionCapabilitiesOpen(true)}
        capabilitiesCount={
          (sessionCapabilities.data?.mcp.length ?? 0) +
          (sessionCapabilities.data?.skills.length ?? 0)
        }
        capabilitiesTriggerRef={capabilitiesTriggerRef}
        onTitleChange={(newTitle: string) => {
          setCustomSessionTitle(newTitle);
          if (currentSessionId) {
            updateHistoryTitle(currentSessionId, newTitle);
          }
        }}
        onRegenerateTitle={() => {
          if (currentSessionId) {
            regenerateHistoryTitle(currentSessionId, currentProvider);
          }
        }}
      />

      <SessionCapabilitiesDrawer
        open={sessionCapabilitiesOpen && currentView === 'chat'}
        data={sessionCapabilities.data}
        loading={sessionCapabilities.loading}
        error={sessionCapabilities.error}
        triggerRef={capabilitiesTriggerRef}
        onClose={() => setSessionCapabilitiesOpen(false)}
        onRefresh={sessionCapabilities.request}
      />

      <AnimatePresence mode="wait">
        {currentView === 'settings' ? (
          <AnimatedView key="settings">
            <SettingsView
              onClose={() => setCurrentView('chat')}
              initialTab={settingsInitialTab}
              currentProvider={currentProvider}
              streamingEnabled={streamingEnabledSetting}
              onStreamingEnabledChange={handleStreamingEnabledChange}
              showThinkingEnabled={showThinkingEnabledSetting}
              onShowThinkingEnabledChange={handleShowThinkingEnabledChange}
              sendShortcut={sendShortcut}
              onSendShortcutChange={handleSendShortcutChange}
              autoOpenFileEnabled={autoOpenFileEnabled}
              onAutoOpenFileEnabledChange={handleAutoOpenFileEnabledChange}
              detailedOutputEnabled={detailedOutputEnabled}
              onDetailedOutputEnabledChange={handleDetailedOutputEnabledChange}
              permissionDialogTimeoutSeconds={permissionDialogTimeoutSeconds}
              onPermissionDialogTimeoutChange={setPermissionDialogTimeoutSeconds}
              avatarConfig={avatarConfig}
              onAssistantAvatarChange={setAssistantAvatarSelection}
              onUserAvatarChange={setUserAvatarSelection}
              onUploadAssistantAvatar={uploadAssistantAvatar}
              onUploadUserAvatar={uploadUserAvatar}
            />
          </AnimatedView>
        ) : currentView === 'chat' ? (
          <AnimatedView key="chat">
            <ModelProviderProvider
              value={{
                currentProvider,
                selectedModel,
                selectedModelIdentifier,
                permissionMode,
                selectedAgent,
                activeProviderConfig,
                reasoningEffort,
                streamingEnabledSetting,
                showThinkingEnabledSetting,
                sendShortcut,
                autoOpenFileEnabled,
                longContextEnabled,
                usagePercentage,
                usageUsedTokens,
                usageMaxTokens,
                tokenDetail,
                handleModeSelect,
                handleModelSelect,
                handleAgentSelect,
                handleReasoningChange,
                handleStreamingEnabledChange,
                handleShowThinkingEnabledChange,
                handleAutoOpenFileEnabledChange,
                handleLongContextChange,
                dshPreset,
                handleDshPresetChange,
              }}
            >
              <ChatScreen
                mergedMessages={mergedMessages}
                getMessageText={getMessageText}
                getContentBlocks={getContentBlocks}
                findToolResult={findToolResult}
                getToolResultRaw={getToolResultRaw}
                subagents={subagents}
                globalTodos={globalTodos}
                filteredFileChanges={filteredFileChanges}
                subagentHistoryCtxValue={subagentHistoryCtxValue}
                sessionIdCtxValue={sessionIdCtxValue}
                chatInputRef={chatInputRef}
                messagesContainerRef={messagesContainerRef}
                messagesEndRef={messagesEndRef}
                inputAreaRef={inputAreaRef}
                messageNodeMapRef={messageNodeMapRef}
                userCollapsedRef={userCollapsedRef}
                messageListRef={messageListRef}
                isAutoScrollingRef={isAutoScrollingRef}
                isUserAtBottomRef={isUserAtBottomRef}
                anchorCollapsedCount={anchorCollapsedCount}
                setAnchorCollapsedCount={setAnchorCollapsedCount}
                onMessageNodeRef={handleMessageNodeRef}
                statusPanelExpanded={statusPanelExpanded}
                forceStatusUpdate={forceStatusUpdate}
                onUndoFile={handleUndoFile}
                onDiscardAll={onDiscardAll}
                onKeepAll={handleKeepAll}
                onSubmit={handleSubmit}
                onInterrupt={interruptSession}
                onRewind={handleOpenRewindSelectDialog}
                onNavigateToProviderSettings={handleNavigateToProviderSettings}
                onProviderSelect={wrappedHandleProviderSelect}
                sessionTitle={sessionTitle}
                detailedOutputEnabled={detailedOutputEnabled}
                sessionThinkingAvailable={sessionCapabilities.data?.thinkingAvailable ?? undefined}
                avatarConfig={avatarConfig}
                messageQueue={messageQueue}
                queueRecovery={queueRecovery}
                onRemoveFromQueue={dequeueMessage}
                onSendFromQueue={handleSendQueuedMessage}
                onSteerFromQueue={handleSteerQueuedMessage}
                canSteerQueue={Boolean(sessionCapabilities.data?.steerAvailable) && loading}
                onEditFromQueue={handleEditQueuedMessage}
                onReorderQueue={reorderMessage}
              />
            </ModelProviderProvider>
          </AnimatedView>
        ) : (
          <AnimatedView key="history">
            <HistoryView
              historyData={historyData}
              currentProvider={currentProvider}
              onLoadSession={loadHistorySession}
              onDeleteSession={deleteHistorySession}
              onDeleteSessions={deleteHistorySessions}
              onArchiveSessions={archiveHistorySessions}
              onExportSession={exportHistorySession}
              onPrintSessionPdf={printSessionPdf}
              onToggleFavorite={toggleFavoriteSession}
              onUpdateTitle={updateHistoryTitle}
              onRegenerateTitle={regenerateHistoryTitle}
              onConvertToCliSession={convertToCliSession}
              onLoadPage={handleLoadHistoryPage}
            />
          </AnimatedView>
        )}
      </AnimatePresence>

      <div id="image-preview-root" />

      <AppDialogs
        showNewSessionConfirm={showNewSessionConfirm}
        onConfirmNewSession={handleConfirmNewSession}
        onCancelNewSession={handleCancelNewSession}
        showInterruptConfirm={showInterruptConfirm}
        onConfirmInterrupt={handleConfirmInterrupt}
        onCancelInterrupt={handleCancelInterrupt}
        rewindableMessages={rewindableMessages}
        onRewindSelect={handleRewindSelect}
        onRewindSelectCancel={handleRewindSelectCancel}
        onRewindConfirm={handleRewindConfirm}
        onRewindCancel={handleRewindCancel}
        permissionDialogTimeoutSeconds={permissionDialogTimeoutSeconds}
        onPlanApprovalModeChange={(mode) => handleModeSelect(mode as PermissionMode)}
      />
    </>
  );
};

export default App;
