import { type RefObject, useCallback, useLayoutEffect, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ChatInputBox } from './ChatInputBox';
import type { Attachment, ChatInputBoxHandle } from './ChatInputBox/types';
import type { QueueRecoveryState } from '../hooks/useMessageQueue';
import { MessageAnchorRail } from './MessageAnchorRail';
import { MessageList } from './MessageList';
import { TurnDirectory } from './TurnDirectory';
import { HistoryTurn } from './HistoryTurn';
import { ScrollControl } from './ScrollControl';
import { StatusPanel, StatusPanelErrorBoundary } from './StatusPanel';
import { ClaudeBackgroundTasksPanel } from './StatusPanel/ClaudeBackgroundTasksPanel';
import { WelcomeScreen } from './WelcomeScreen';
import { ConversationSearch } from './ConversationSearch';
import SideQuestionPanel from './SideQuestionPanel';
import type { MessageListRevealHandle } from './ConversationSearch/types';
import {
  SessionIdContext,
  SubagentHistoryContext,
  ToolResultRawContext,
} from '../contexts/SubagentContext';
import { useMessages } from '../contexts/MessagesContext';
import { useModelProvider } from '../contexts/ModelProviderContext';
import { useSession } from '../contexts/SessionContext';
import { useUIState } from '../contexts/UIStateContext';
import { useHistoryDirectory } from '../hooks/useHistoryDirectory';
import { extractMarkdownContent } from '../utils/copyUtils';
import type { ClaudeMessage, SubagentHistoryResponse, TodoItem, ToolResultBlock } from '../types';
import type {
  useMessageProcessing,
  useFileChanges,
  useSubagents,
  useFileChangesManagement,
  useMessageQueue,
} from '../hooks';
import type { GetToolResultRawFn } from '../contexts/SubagentContext';
import type { AvatarConfig } from '../types/avatar';
import { reconcileMessageKeys, type MessageKeySnapshot } from '../utils/messageUtils';

type MessageQueueValue = ReturnType<typeof useMessageQueue>['queue'];
type SubagentList = ReturnType<typeof useSubagents>;
type FileChangeList = ReturnType<typeof useFileChanges>;
type FileChangeMgmt = ReturnType<typeof useFileChangesManagement>;

interface ChatScreenProps {
  // Computed message data
  mergedMessages: ClaudeMessage[];
  getMessageText: (message: ClaudeMessage) => string;
  getContentBlocks: ReturnType<typeof useMessageProcessing>['getContentBlocks'];
  findToolResult: (toolUseId?: string, messageIndex?: number) => ToolResultBlock | null;
  getToolResultRaw: GetToolResultRawFn;

  // Subagent / status panel data
  subagents: SubagentList;
  globalTodos: TodoItem[];
  filteredFileChanges: FileChangeList;
subagentHistoryCtxValue: Record<string, SubagentHistoryResponse>;
  sessionIdCtxValue: { currentSessionId: string | null; currentProvider: string };

  // Refs
  chatInputRef: RefObject<ChatInputBoxHandle | null>;
  messagesContainerRef: RefObject<HTMLDivElement | null>;
  messagesEndRef: RefObject<HTMLDivElement | null>;
  inputAreaRef: RefObject<HTMLDivElement | null>;
  messageNodeMapRef: RefObject<Map<string, HTMLDivElement>>;
  userCollapsedRef: RefObject<boolean>;
  /** Imperative handle exposing `revealAll()` to the in-page search panel. */
  messageListRef: RefObject<MessageListRevealHandle | null>;
  /** Cooperate with useScrollBehavior to avoid pausing auto-follow during search scrolls. */
  isAutoScrollingRef?: React.RefObject<boolean>;
  /** Current auto-follow position, shared with the streaming screen-reader announcer. */
  isUserAtBottomRef: React.RefObject<boolean>;

  // Anchor rail
  anchorCollapsedCount: number;
  setAnchorCollapsedCount: React.Dispatch<React.SetStateAction<number>>;
  onMessageNodeRef: (id: string, node: HTMLDivElement | null) => void;

  // Status panel
  statusPanelExpanded: boolean;
  forceStatusUpdate: React.Dispatch<React.SetStateAction<number>>;
  onUndoFile: FileChangeMgmt['handleUndoFile'];
  onDiscardAll: () => void;
  onKeepAll: FileChangeMgmt['handleKeepAll'];

  // Submit / interrupt / nav
  onSubmit: (content: string, attachments?: Attachment[]) => void;
  onInterrupt: () => void;
  onRewind: () => void;
  onNavigateToProviderSettings: () => void;
  onProviderSelect: (providerId: string) => void;
  detailedOutputEnabled?: boolean;
  /** Actual thinking capability negotiated by the current backend session. */
  sessionThinkingAvailable?: boolean;
  avatarConfig?: AvatarConfig | null;

  sessionTitle: string;

  // Message queue
  messageQueue: MessageQueueValue;
  queueRecovery?: QueueRecoveryState;
  onRemoveFromQueue: (id: string) => void;
  onSendFromQueue?: (id: string) => void;
  onSteerFromQueue?: (id: string) => void;
  canSteerQueue?: boolean;
  onEditFromQueue?: (id: string) => void;
  onReorderQueue?: (orderedIds: string[]) => void;
}

/**
 * Renders the chat view (messages list, status panel, input box, scroll control).
 * Reads loading / streaming flags directly from MessagesContext, navigation
 * actions from UIStateContext, currentSessionId from SessionContext, and
 * model/provider state from ModelProviderContext to avoid prop drilling
 * those fields from App.tsx.
 *
 * Stage 5 of TASK-P1-01.
 */
export const ChatScreen = ({
  mergedMessages,
  getMessageText,
  getContentBlocks,
  findToolResult,
  getToolResultRaw,
  subagents,
  globalTodos,
  filteredFileChanges,
  subagentHistoryCtxValue,
  sessionIdCtxValue,
  chatInputRef,
  messagesContainerRef,
  messagesEndRef,
  inputAreaRef,
  messageNodeMapRef,
  userCollapsedRef,
  messageListRef,
  isAutoScrollingRef,
  isUserAtBottomRef,
  anchorCollapsedCount,
  setAnchorCollapsedCount,
  onMessageNodeRef,
  statusPanelExpanded,
  forceStatusUpdate,
  onUndoFile,
  onDiscardAll,
  onKeepAll,
  onSubmit,
  onInterrupt,
  onRewind,
  onNavigateToProviderSettings,
  onProviderSelect,
  detailedOutputEnabled = false,
  sessionThinkingAvailable,
  avatarConfig,
  messageQueue,
  queueRecovery,
  onRemoveFromQueue,
  onSendFromQueue,
  onSteerFromQueue,
  canSteerQueue,
  onEditFromQueue,
  onReorderQueue,
}: ChatScreenProps) => {
  const { t } = useTranslation();

  // Model / provider state from context (replaces ~26 props)
  const {
    currentProvider,
    selectedModel,
    selectedModelIdentifier,
    permissionMode,
    selectedAgent,
    reasoningEffort,
    streamingEnabledSetting,
    showThinkingEnabledSetting,
    sendShortcut,
    autoOpenFileEnabled,
    usagePercentage,
    usageUsedTokens,
    usageMaxTokens,
    tokenDetail,
    handleModeSelect,
    handleModelSelect,
    handleAgentSelect,
    handleReasoningChange,
    handleShowThinkingEnabledChange,
    handleStreamingEnabledChange,
    handleAutoOpenFileEnabledChange,
    dshPreset,
    handleDshPresetChange,
  } = useModelProvider();

  const {
    messages,
    loading,
    isThinking,
    streamingActive,
    loadingStartTime,
    queueDisplayState,
    queueAheadCount,
    subagentHistories,
  } = useMessages();
  const { currentSessionId } = useSession();
  const previousMessageKeySnapshotRef = useRef<MessageKeySnapshot | undefined>(undefined);
  const messageKeySnapshot = useMemo(
    () => reconcileMessageKeys(
      mergedMessages,
      previousMessageKeySnapshotRef.current,
      `${currentProvider}:${currentSessionId ?? 'active-session'}`,
    ),
    [currentProvider, currentSessionId, mergedMessages],
  );
  useLayoutEffect(() => {
    previousMessageKeySnapshotRef.current = messageKeySnapshot;
  }, [messageKeySnapshot]);
  const {
    setSettingsInitialTab,
    setCurrentView,
    contextInfo,
    setContextInfo,
    addToast,
    draftInput,
    setDraftInput,
    openChangelogDialog,
    searchOpen,
    setSearchOpen,
  } = useUIState();
  const handleSubmit = useCallback((content: string, attachments?: Attachment[]) => {
    onSubmit(content, attachments);
  }, [onSubmit]);

  // Stable callback so MessageList's memo isn't busted by a fresh inline
  // function on every ChatScreen render (these setters are stable).
  const handleNavigateToDependencySettings = useCallback(() => {
    setSettingsInitialTab('dependencies');
    setCurrentView('settings');
  }, [setSettingsInitialTab, setCurrentView]);

  // Signal that the search hook can listen to for re-scanning. Combines
  // length + last timestamp + streaming flag + last-message content size.
  //
  // The content size is REQUIRED because during streaming the last assistant
  // message accumulates content while length / timestamp / isStreaming all
  // stay the same — without this sub-signal the hook would never re-scan the
  // new chunks (see code review feedback).
  //
  // ClaudeMessage.content is `string | undefined` at the top level, but the
  // streaming pipeline actually appends to `raw.message.content[]` (an array
  // of content blocks: text / tool_use / tool_result). Assistant tool-calling
  // messages are ALWAYS array-shaped on `raw`, so measuring ONLY top-level
  // string content silently freezes the signal in the most common streaming
  // case. We measure both shapes by summing inner text lengths.
  const searchSignal = useMemo(() => {
    const last = mergedMessages[mergedMessages.length - 1];
    let lastLen = 0;
    if (typeof last?.content === 'string') {
      lastLen = last.content.length;
    }
    // Walk raw blocks (text/tool_use/tool_result) and sum their textual size.
    // `raw` is either an object with `content[]` or `message.content[]`, or
    // sometimes a plain string. We use a tolerant shape with `unknown`.
    const rawHolder = last?.raw as
      { content?: unknown; message?: { content?: unknown } } | string | undefined;
    const rawBlocks =
      typeof rawHolder === 'object' && rawHolder !== null
        ? (rawHolder.content ?? rawHolder.message?.content)
        : undefined;
    if (Array.isArray(rawBlocks)) {
      for (const block of rawBlocks) {
        const b = block as { text?: unknown; content?: unknown };
        if (typeof b.text === 'string') lastLen += b.text.length;
        else if (typeof b.content === 'string') lastLen += b.content.length;
      }
    }
    return `${mergedMessages.length}|${last?.timestamp ?? ''}|${last?.isStreaming ? 'S' : 'F'}|${lastLen}`;
  }, [mergedMessages]);

  const handleSearchClose = useCallback(() => {
    setSearchOpen(false);
  }, [setSearchOpen]);

  // 提问目录(B2 跨分页提问导航):能力位由后端分页游标推导,前端不判定。
  const directory = useHistoryDirectory({ currentProvider, currentSessionId });

  // 返回最新消息:清预览 + 恢复自动跟随并滚到底部。
  const returnToLatest = useCallback(() => {
    directory.close();
    isUserAtBottomRef.current = true;
    const container = messagesContainerRef.current;
    container?.scrollTo({ top: container.scrollHeight });
  }, [directory, isUserAtBottomRef, messagesContainerRef]);

  const historyTurn = useMemo(() => {
    if (!currentSessionId || !directory.selection) return undefined;
    const ordinal = directory.earlier.indexOf(directory.selection.prompt) + 1;
    return (
      <HistoryTurn
        key={directory.selection.prompt.id}
        selection={directory.selection}
        ordinal={ordinal > 0 ? ordinal : 1}
        onReturn={returnToLatest}
        t={t}
        getMessageText={getMessageText}
        getContentBlocks={getContentBlocks}
        extractMarkdownContent={extractMarkdownContent}
        currentProvider={currentProvider}
        detailedOutputEnabled={detailedOutputEnabled}
        typewriterEnabled={streamingEnabledSetting}
        avatarConfig={avatarConfig}
      />
    );
  }, [
    avatarConfig,
    currentProvider,
    currentSessionId,
    directory,
    detailedOutputEnabled,
    streamingEnabledSetting,
    getContentBlocks,
    getMessageText,
    returnToLatest,
    t,
  ]);

  return (
    <div className="chat-view">
      <div className="messages-shell">
        <MessageAnchorRail
          messages={mergedMessages}
          messageKeys={messageKeySnapshot.keys}
          collapsedCount={anchorCollapsedCount}
          containerRef={messagesContainerRef}
          messageNodeMap={messageNodeMapRef}
          messageListRef={messageListRef}
          addToast={addToast}
        />
        <ConversationSearch
          open={searchOpen}
          onClose={handleSearchClose}
          containerRef={messagesContainerRef}
          messagesSignal={searchSignal}
          messageListRef={messageListRef}
          isAutoScrollingRef={isAutoScrollingRef}
        />
        {/* 与 ConversationSearch 同锚位(top-right),搜索面板打开时让位。 */}
        {!searchOpen && <TurnDirectory directory={directory} />}
        <SideQuestionPanel />
        <div className="messages-container" ref={messagesContainerRef}>
          {messages.length === 0 && (
            <WelcomeScreen
              currentProvider={currentProvider}
              currentModelId={selectedModel}
              t={t}
              onProviderChange={onProviderSelect}
              onVersionClick={openChangelogDialog}
            />
          )}

          <SessionIdContext.Provider value={sessionIdCtxValue}>
            <SubagentHistoryContext.Provider value={subagentHistoryCtxValue}>
              <ToolResultRawContext.Provider value={getToolResultRaw}>
                <MessageList
                  ref={messageListRef}
                  messages={mergedMessages}
                  messageKeys={messageKeySnapshot.keys}
                  streamingActive={streamingActive}
                  isThinking={isThinking}
                  loading={loading}
                  loadingStartTime={loadingStartTime}
                  queueDisplayState={queueDisplayState}
                  queueAheadCount={queueAheadCount}
                  t={t}
                  getMessageText={getMessageText}
                  getContentBlocks={getContentBlocks}
                  findToolResult={findToolResult}
                  extractMarkdownContent={extractMarkdownContent}
                  messagesEndRef={messagesEndRef}
                  onMessageNodeRef={onMessageNodeRef}
                  onCollapsedCountChange={setAnchorCollapsedCount}
                  onNavigateToProviderSettings={onNavigateToProviderSettings}
                  onNavigateToDependencySettings={handleNavigateToDependencySettings}
                  currentProvider={currentProvider}
                  currentSessionId={currentSessionId}
                  isUserAtBottomRef={isUserAtBottomRef}
                  detailedOutputEnabled={detailedOutputEnabled}
                  typewriterEnabled={streamingEnabledSetting}
                  avatarConfig={avatarConfig}
                  historyTurn={historyTurn}
                />
              </ToolResultRawContext.Provider>
            </SubagentHistoryContext.Provider>
          </SessionIdContext.Provider>
        </div>
      </div>

      <ScrollControl containerRef={messagesContainerRef} inputAreaRef={inputAreaRef} />

      {/* Zero-height anchor: its pill rides the status tabs' top border. */}
      <ClaudeBackgroundTasksPanel provider={currentProvider} sessionId={currentSessionId}
        foregroundActive={streamingActive} onStop={onInterrupt} />

      <StatusPanelErrorBoundary>
        <StatusPanel
          todos={globalTodos}
          fileChanges={filteredFileChanges}
          subagents={subagents}
          subagentHistories={subagentHistories}
          currentSessionId={currentSessionId}
          currentProvider={currentProvider}
          expanded={statusPanelExpanded}
          isStreaming={streamingActive}
          onUndoFile={onUndoFile}
          onDiscardAll={onDiscardAll}
          onKeepAll={onKeepAll}
        />
      </StatusPanelErrorBoundary>

      <div className="input-area" ref={inputAreaRef}>
        <ChatInputBox
          ref={chatInputRef}
          isLoading={loading}
          selectedModel={selectedModel}
          selectedModelIdentifier={selectedModelIdentifier}
          permissionMode={permissionMode}
          currentProvider={currentProvider}
          usagePercentage={usagePercentage}
          usageUsedTokens={usageUsedTokens}
          usageMaxTokens={usageMaxTokens}
          tokenDetail={tokenDetail}
          showUsage={true}
          showThinkingEnabled={showThinkingEnabledSetting}
          placeholder={
            sendShortcut === 'cmdEnter'
              ? t('chat.inputPlaceholderCmdEnter')
              : t('chat.inputPlaceholderEnter')
          }
          value={draftInput}
          onInput={setDraftInput}
          onSubmit={handleSubmit}
          onStop={onInterrupt}
          onModeSelect={handleModeSelect}
          onModelSelect={handleModelSelect}
          onProviderSelect={onProviderSelect}
          reasoningEffort={reasoningEffort}
          sessionThinkingAvailable={sessionThinkingAvailable}
          onReasoningChange={handleReasoningChange}
          onShowThinkingEnabledChange={handleShowThinkingEnabledChange}
          streamingEnabled={streamingEnabledSetting}
          onStreamingEnabledChange={handleStreamingEnabledChange}
          sendShortcut={sendShortcut}
          selectedAgent={selectedAgent}
          onAgentSelect={handleAgentSelect}
          activeFile={contextInfo?.file}
          selectedLines={
            contextInfo?.startLine !== undefined && contextInfo?.endLine !== undefined
              ? contextInfo.startLine === contextInfo.endLine
                ? `L${contextInfo.startLine}`
                : `L${contextInfo.startLine}-${contextInfo.endLine}`
              : undefined
          }
          onClearContext={() => setContextInfo(null)}
          onOpenAgentSettings={() => {
            setSettingsInitialTab('agents');
            setCurrentView('settings');
          }}
          onOpenCliSettings={() => {
            // 本地适配:CLI 管理面在「依赖/CLI 环境」页(CliEnvironmentSection),
            // 无 upstream 的 providers→cli 子页签,深链直指 dependencies。
            setSettingsInitialTab('dependencies');
            setCurrentView('settings');
          }}
          onOpenPromptSettings={() => {
            setSettingsInitialTab('prompts');
            setCurrentView('settings');
          }}
          onOpenModelSettings={() => {
            setSettingsInitialTab('models');
            setCurrentView('settings');
          }}
          hasMessages={messages.length > 0}
          onRewind={onRewind}
          statusPanelExpanded={statusPanelExpanded}
          onToggleStatusPanel={() => {
            userCollapsedRef.current = !userCollapsedRef.current;
            forceStatusUpdate((c) => c + 1);
          }}
          addToast={addToast}
          messageQueue={messageQueue}
          queueRecovery={queueRecovery}
          onRemoveFromQueue={onRemoveFromQueue}
          onSendFromQueue={onSendFromQueue}
          onSteerFromQueue={onSteerFromQueue}
          canSteerQueue={canSteerQueue}
          onEditFromQueue={onEditFromQueue}
          onReorderQueue={onReorderQueue}
          autoOpenFileEnabled={autoOpenFileEnabled}
          onAutoOpenFileEnabledChange={handleAutoOpenFileEnabledChange}
          dshPreset={dshPreset}
          onDshPresetChange={handleDshPresetChange}
        />
      </div>
    </div>
  );
};
