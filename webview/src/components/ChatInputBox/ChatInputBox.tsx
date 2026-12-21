import {
  forwardRef,
  memo,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import type {
  Attachment,
  ChatInputBoxHandle,
  ChatInputBoxProps,
  FileTagInfo,
  ModelInfo,
  PermissionMode,
} from './types.js';
import { CLAUDE_ROLE_MODEL_IDS } from './types.js';
import { ChatInputBoxHeader } from './ChatInputBoxHeader.js';
import { ChatInputBoxFooter } from './ChatInputBoxFooter.js';
import { ResizeHandles } from './ResizeHandles.js';
import {
  useTextContent,
  useFileTags,
  useQuoteTags,
  useTooltip,
  useKeyboardNavigation,
  useIMEComposition,
  usePasteAndDrop,
  usePromptEnhancer,
  useGlobalCallbacks,
  useInputHistory,
  useSubmitHandler,
  useKeyboardHandler,
  useNativeEventCapture,
  useControlledValueSync,
  useChatInputAttachmentsCoordinator,
  useChatInputCompletionsCoordinator,
  useChatInputSelectionController,
  useResetAttachmentsOnSessionChange,
  useSpaceKeyListener,
  useResizableChatInputBox,
} from './hooks/index.js';
import { debounce } from './utils/debounce.js';
import { perfTimer } from '../../utils/debug.js';
import { DEBOUNCE_TIMING } from '../../constants/performance.js';
import { SessionContext } from '../../contexts/SessionContext.js';
import { ContextMenu } from '../ContextMenu';
import { useContextMenu, copySelection, pasteAtCursor, insertNewline } from '../../hooks/useContextMenu.js';
import './styles.css';

/**
 * ChatInputBox - Chat input component
 * Uses contenteditable div with auto height adjustment, IME handling, @ file references, / slash commands
 *
 * Performance optimizations:
 * - Uses uncontrolled mode with useImperativeHandle for minimal re-renders
 * - Debounced onInput callback to reduce parent component updates
 * - Cached getTextContent to avoid repeated DOM traversal
 */
export const ChatInputBox = memo(forwardRef<ChatInputBoxHandle, ChatInputBoxProps>(
  (
    {
      isLoading = false,
      selectedModel = CLAUDE_ROLE_MODEL_IDS.sonnet,
      selectedModelIdentifier,
      permissionMode = 'default',
      currentProvider = 'claude',
      dshPreset,
      onDshPresetChange,
      usagePercentage = 0,
      usageUsedTokens,
      usageMaxTokens,
      tokenDetail,
      showUsage = true,
      attachments: externalAttachments,
      placeholder = '', // Will be passed from parent via t('chat.inputPlaceholder')
      disabled = false,
      value,
      onSubmit,
      onStop,
      onInput,
      onAddAttachment,
      onRemoveAttachment,
      onModeSelect,
      onModelSelect,
      onProviderSelect,
      reasoningEffort = 'high',
      sessionThinkingAvailable,
      onReasoningChange,
      codexFastMode = 'normal',
      onCodexFastModeChange,
      activeFile,
      selectedLines,
      onClearContext,
      showThinkingEnabled,
      onShowThinkingEnabledChange,
      streamingEnabled,
      onStreamingEnabledChange,
      sendShortcut = 'enter',
      selectedAgent,
      onAgentSelect,
      onOpenAgentSettings,
      onOpenPromptSettings,
      onOpenModelSettings,
      onOpenCliSettings,
      hasMessages = false,
      onRewind,
      statusPanelExpanded = true,
      onToggleStatusPanel,
      addToast,
      messageQueue,
      queueRecovery,
      onRemoveFromQueue,
      onSendFromQueue,
      onSteerFromQueue,
      canSteerQueue,
      onEditFromQueue,
      onReorderQueue,
      autoOpenFileEnabled,
      onAutoOpenFileEnabledChange,
    }: ChatInputBoxProps,
    ref: React.ForwardedRef<ChatInputBoxHandle>
  ) => {
    const { t } = useTranslation();

    const {
      attachments,
      setInternalAttachments,
      clearAttachmentsDraft,
      handleAddAttachment,
      handleRemoveAttachment,
    } = useChatInputAttachmentsCoordinator({
      externalAttachments,
      onAddAttachment,
      onRemoveAttachment,
    });

    // Reset draft attachments + clear JCEF ghosting when the session changes, so
    // attachments don't drift into a new conversation and leave stale thumbnails.
    // SessionContext is read null-safely so this component still mounts in tests
    // without a SessionProvider.
    const sessionCtx = useContext(SessionContext);
    const clearInternalAttachments = useCallback(() => {
      setInternalAttachments([]);
      clearAttachmentsDraft?.();
    }, [setInternalAttachments, clearAttachmentsDraft]);
    useResetAttachmentsOnSessionChange({
      currentSessionId: sessionCtx?.currentSessionId ?? null,
      isControlled: externalAttachments !== undefined,
      clearInternalAttachments,
    });

    // Input element refs and state
    const containerRef = useRef<HTMLDivElement>(null);
    const editableRef = useRef<HTMLDivElement>(null);
    const editableWrapperRef = useRef<HTMLDivElement>(null);
    const submittedOnEnterRef = useRef(false);
    const completionSelectedRef = useRef(false);
    const closeAllCompletionsRef = useRef<() => void>(() => {});
    const handleInputRef = useRef<() => void>(() => {});
    const [hasContent, setHasContent] = useState(false);

    // Flag to track if we're updating from external value
    const isExternalUpdateRef = useRef(false);

    // Shared composing state ref - created early so it can be used by detectAndTriggerCompletion
    // This ref is synced with useIMEComposition's isComposingRef
    const sharedComposingRef = useRef(false);

    // Text content hook
    const { getTextContent, invalidateCache } = useTextContent({ editableRef });

    // Close all completions helper
    const closeAllCompletions = useCallback(() => {
      closeAllCompletionsRef.current();
    }, []);

    // File tags hook
    const { renderFileTags, pathMappingRef, justRenderedTagRef, extractFileTags, setCursorAfterPath } = useFileTags({
      editableRef,
      getTextContent,
      onCloseCompletions: closeAllCompletions,
    });

    // Quote tags hook (renders inline quote chips from quote tokens)
    const { renderQuoteTags } = useQuoteTags({ editableRef });

    // Tooltip hook
    const { tooltip, handleMouseOver, handleMouseLeave } = useTooltip({
      containerRef: editableRef,
    });

    // Context menu hook
    const ctxMenu = useContextMenu();

    /**
     * Clear input box
     */
    const clearInput = useCallback(() => {
      if (editableRef.current) {
        editableRef.current.innerHTML = '';
        editableRef.current.style.height = 'auto';
        setHasContent(false);
        // Notify parent component that input is cleared
        onInput?.('');
      }
    }, [onInput]);

    /**
     * Adjust input box height
     * Let contenteditable element expand naturally (height: auto),
     * outer container (.input-editable-wrapper) controls scrolling via max-height and overflow-y.
     * This avoids double scrollbar issue from outer + inner element scrolling.
     */
    const adjustHeight = useCallback(() => {
      const el = editableRef.current;
      if (!el) return;

      // Ensure height is auto, expanded by content
      el.style.height = 'auto';
      // Hide inner scrollbar, completely rely on outer container scrolling
      el.style.overflowY = 'hidden';
    }, []);

    // Create debounced version of renderFileTags
    const debouncedRenderFileTags = useMemo(
      () => debounce(renderFileTags, DEBOUNCE_TIMING.FILE_TAG_RENDERING_MS),
      [renderFileTags]
    );

    const {
      fileCompletion,
      commandCompletion,
      agentCompletion,
      promptCompletion,
      dollarCommandCompletion,
      inlineCompletion,
      debouncedDetectCompletion,
      syncInlineCompletion,
      setRenderFileTags,
    } = useChatInputCompletionsCoordinator({
      editableRef,
      sharedComposingRef,
      justRenderedTagRef,
      getTextContent,
      pathMappingRef,
      setCursorAfterPath,
      closeAllCompletionsRef,
      handleInputRef,
      currentProvider,
      onAgentSelect,
      onOpenAgentSettings,
      onOpenPromptSettings,
    });

    // Performance optimization: Debounced onInput callback
    // Reduces parent component re-renders during rapid typing
    // Also skips during IME composition to prevent parent re-renders that cause JCEF stutter
    const debouncedOnInput = useMemo(
      () =>
        debounce((text: string) => {
          // Skip if this is an external value update to avoid loops
          if (isExternalUpdateRef.current) {
            isExternalUpdateRef.current = false;
            return;
          }
          // Skip during active IME composition to prevent parent re-renders
          // that can disrupt Korean/CJK input in JCEF environments.
          // The update will be triggered after compositionEnd via handleInput.
          if (sharedComposingRef.current) {
            return;
          }
          onInput?.(text);
        }, DEBOUNCE_TIMING.ON_INPUT_CALLBACK_MS),
      [onInput]
    );

    /**
     * Handle input event (optimized: use debounce to reduce performance overhead)
     */
    const handleInput = useCallback(
      () => {
        const timer = perfTimer('handleInput');

        // Only trust our own isComposingRef for IME state detection.
        // JCEF's InputEvent.isComposing is unreliable (can be false during active
        // composition, or true after compositionEnd). Our ref is set synchronously
        // by compositionStart/End and keyCode 229 detection, making it the sole
        // reliable source of truth.
        if (isComposingRef.current) {
          return;
        }

        // Cancel any pending compositionEnd fallback timeout.
        // The normal input event path handles state sync, so the fallback
        // (which would redundantly call handleInput again) is no longer needed.
        // This prevents: 1) double handleInput calls, 2) debouncedOnInput timer
        // reset that delays parent notification by an extra 100ms.
        cancelPendingFallback();

        // Invalidate cache since content changed
        invalidateCache();
        timer.mark('invalidateCache');

        const text = getTextContent();
        timer.mark('getTextContent');

        // Remove zero-width and other invisible characters before checking if empty, ensure placeholder shows when only zero-width characters remain
        const cleanText = text.replace(/[\u200B-\u200D\uFEFF]/g, '');
        const isEmpty = !cleanText.trim();

        // If content is empty, clear innerHTML to ensure :empty pseudo-class works (show placeholder)
        if (isEmpty && editableRef.current) {
          editableRef.current.innerHTML = '';
        }

        // Adjust height
        adjustHeight();
        timer.mark('adjustHeight');

        // Trigger completion detection and state update
        debouncedDetectCompletion();
        setHasContent(!isEmpty);

        // Update inline history completion
        syncInlineCompletion(text);

        // Notify parent component (use debounced version to reduce re-renders)
        // If determined empty (only zero-width characters), pass empty string to parent
        debouncedOnInput(isEmpty ? '' : text);

        // Trigger file tag rendering so @path text is converted to chips.
        // Covers non-keyboard input paths (history restore, paste, etc.)
        // that don't fire the space-key listener.
        debouncedRenderFileTags();

        timer.end();
      },
      [
        getTextContent,
        adjustHeight,
        debouncedDetectCompletion,
        debouncedOnInput,
        debouncedRenderFileTags,
        invalidateCache,
        syncInlineCompletion,
      ]
    );

    useEffect(() => {
      handleInputRef.current = handleInput;
    }, [handleInput]);

    // IME composition hook (ref-only, no React state to avoid re-renders during composition)
    const {
      isComposingRef,
      lastCompositionEndTimeRef,
      handleCompositionStart: rawHandleCompositionStart,
      handleCompositionEnd: rawHandleCompositionEnd,
      cancelPendingFallback,
    } = useIMEComposition({
      handleInput,
    });

    // Wrap composition handlers to sync sharedComposingRef (used by completion detection)
    // Both refs are now set synchronously — no RAF, no race conditions.
    const handleCompositionStart = useCallback(() => {
      rawHandleCompositionStart();
      sharedComposingRef.current = true;
    }, [rawHandleCompositionStart]);

    const handleCompositionEnd = useCallback(() => {
      rawHandleCompositionEnd();
      sharedComposingRef.current = false;
    }, [rawHandleCompositionEnd]);

    useEffect(() => {
      setRenderFileTags(renderFileTags);
    }, [renderFileTags, setRenderFileTags]);

    const { record: recordInputHistory, handleKeyDown: handleHistoryKeyDown } = useInputHistory({
      editableRef,
      getTextContent,
      handleInput,
    });

    // Keyboard navigation hook
    const { handleMacCursorMovement } = useKeyboardNavigation({
      editableRef,
      handleInput,
    });

    /**
     * Handle keyboard down event (for detecting space to trigger file tag rendering)
     * Optimized: use debounce for delayed rendering
     */
    const handleKeyDownForTagRendering = useCallback(
      (e: KeyboardEvent) => {
        // If space key pressed, use debounce for delayed file tag rendering
        if (e.key === ' ') {
          debouncedRenderFileTags();
        }
      },
      [debouncedRenderFileTags]
    );

    const handleSubmit = useSubmitHandler({
      getTextContent,
      extractFileTags,
      invalidateCache,
      attachments,
      isLoading,
      currentProvider,
      clearInput,
      cancelPendingInput: () => {
        debouncedOnInput.cancel();
      },
      externalAttachments,
      setInternalAttachments,
      clearAttachmentsDraft,
      fileCompletion,
      commandCompletion,
      agentCompletion,
      promptCompletion,
      dollarCommandCompletion,
      recordInputHistory,
      onSubmit,
      addToast,
      t,
    });

    // Prompt enhancer hook
    const {
      isEnhancing,
      showEnhancerDialog,
      originalPrompt,
      enhancedPrompt,
      handleEnhancePrompt,
      handleUseEnhancedPrompt,
      handleKeepOriginalPrompt,
      handleCloseEnhancerDialog,
    } = usePromptEnhancer({
      editableRef,
      getTextContent,
      setHasContent,
      onInput,
    });

    // /model slash command: imperative open signal for the model selector dropdown.
    // A monotonically increasing counter; ModelSelect opens whenever it changes.
    const [modelSelectOpenSignal, setModelSelectOpenSignal] = useState(0);
    const openModelSelect = useCallback(() => {
      setModelSelectOpenSignal((signal) => signal + 1);
    }, []);

    // Queued-message edit restore: append prebuilt attachments into the internal
    // attachment state (base64 already decoded; mirrors useAttachmentHandlers' shape).
    const addAttachments = useCallback((restored: Attachment[]) => {
      if (!restored || restored.length === 0) return;
      setInternalAttachments(prev => [...prev, ...restored]);
    }, []);

    // Queued-message edit restore: re-register the message's file references so
    // renderFileTags turns the restored `@displayPath` text back into chips.
    const applyFileTags = useCallback((restored: FileTagInfo[]) => {
      if (!restored || restored.length === 0) return;
      for (const tag of restored) {
        pathMappingRef.current.set(tag.displayPath, tag.absolutePath);
        const hashIndex = tag.displayPath.indexOf('#');
        if (hashIndex !== -1) {
          pathMappingRef.current.set(tag.displayPath.substring(0, hashIndex), tag.absolutePath);
        }
      }
      invalidateCache();
      renderFileTags();
    }, [pathMappingRef, invalidateCache, renderFileTags]);

    const {
      focusInput,
      applyInlineCompletion,
      handleCtxMenuCut,
      handleClearFileContext,
      handleRequestEnableFileContext,
    } = useChatInputSelectionController({
      ref,
      editableRef,
      getTextContent,
      invalidateCache,
      isExternalUpdateRef,
      setHasContent,
      adjustHeight,
      clearInput,
      hasContent,
      extractFileTags,
      applyFileTags,
      openModelSelect,
      addAttachments,
      inlineCompletion,
      handleInput,
      ctxMenu,
      onClearContext,
      onAutoOpenFileEnabledChange,
    });

    const { onKeyDown: handleKeyDown, onKeyUp: handleKeyUp } = useKeyboardHandler({
      isComposingRef,
      lastCompositionEndTimeRef,
      sendShortcut,
      fileCompletion,
      commandCompletion,
      agentCompletion,
      promptCompletion,
      dollarCommandCompletion,
      handleMacCursorMovement,
      handleHistoryKeyDown,
      // Inline completion: Tab key applies suggestion
      inlineCompletion: inlineCompletion.hasSuggestion ? {
        applySuggestion: applyInlineCompletion,
      } : undefined,
      completionSelectedRef,
      submittedOnEnterRef,
      handleSubmit,
    });

    useControlledValueSync({
      value,
      editableRef,
      isComposingRef,
      isExternalUpdateRef,
      getTextContent,
      setHasContent,
      adjustHeight,
      invalidateCache,
    });

    useNativeEventCapture({
      editableRef,
      isComposingRef,
      lastCompositionEndTimeRef,
      sendShortcut,
      fileCompletion,
      commandCompletion,
      agentCompletion,
      promptCompletion,
      dollarCommandCompletion,
      completionSelectedRef,
      submittedOnEnterRef,
      handleSubmit,
      handleEnhancePrompt,
    });

    // Listen for IDEA shortcut send event (dispatched by window.execContextAction)
    useEffect(() => {
      const handler = () => {
        if (!isLoading && !isComposingRef.current) {
          handleSubmit();
        }
      };
      document.addEventListener('ideaSend', handler);
      return () => document.removeEventListener('ideaSend', handler);
    }, [handleSubmit, isLoading]);

    // Paste and drop hook
    const { handlePaste, handleDragOver, handleDrop } = usePasteAndDrop({
      editableRef,
      pathMappingRef,
      getTextContent,
      adjustHeight,
      renderFileTags,
      setHasContent,
      setInternalAttachments,
      onInput,
      closeAllCompletions,
      handleInput,
      flushInput: () => {
        debouncedOnInput.flush();
      },
    });

    /**
     * Handle mode select
     */
    const handleModeSelect = useCallback(
      (mode: PermissionMode) => {
        onModeSelect?.(mode);
      },
      [onModeSelect]
    );

    /**
     * Handle model select
     */
    const handleModelSelect = useCallback(
      (model: ModelInfo) => {
        onModelSelect?.(model);
      },
      [onModelSelect]
    );

    // Global callbacks hook
    useGlobalCallbacks({
      editableRef,
      pathMappingRef,
      getTextContent,
      adjustHeight,
      renderFileTags,
      renderQuoteTags,
      setHasContent,
      onInput,
      closeAllCompletions,
      focusInput,
    });

    useSpaceKeyListener({ editableRef, onKeyDown: handleKeyDownForTagRendering });

    const {
      isResizing: isResizingInputBox,
      containerStyle,
      editableWrapperStyle,
      getHandleProps,
      nudge,
    } = useResizableChatInputBox({
      containerRef,
      editableWrapperRef,
    });

    return (
      <div
        className={`chat-input-box ${isResizingInputBox ? 'is-resizing' : ''}`}
        onClick={focusInput}
        ref={containerRef}
        style={containerStyle}
        onMouseOver={handleMouseOver}
        onMouseLeave={handleMouseLeave}
      >
        <ResizeHandles getHandleProps={getHandleProps} nudge={nudge} />

        <ChatInputBoxHeader
          currentProvider={currentProvider}
          attachments={attachments}
          onRemoveAttachment={handleRemoveAttachment}
          activeFile={activeFile}
          selectedLines={selectedLines}
          usagePercentage={usagePercentage}
          usageUsedTokens={usageUsedTokens}
          usageMaxTokens={usageMaxTokens}
          tokenDetail={tokenDetail}
          showUsage={showUsage}
          onClearContext={handleClearFileContext}
          onAddAttachment={handleAddAttachment}
          selectedAgent={selectedAgent}
          onClearAgent={() => onAgentSelect?.(null)}
          hasMessages={hasMessages}
          onRewind={onRewind}
          statusPanelExpanded={statusPanelExpanded}
          onToggleStatusPanel={onToggleStatusPanel}
          messageQueue={messageQueue}
          queueRecovery={queueRecovery}
          onRemoveFromQueue={onRemoveFromQueue}
          onSendFromQueue={onSendFromQueue}
          onSteerFromQueue={onSteerFromQueue}
          canSteerQueue={canSteerQueue}
          onEditFromQueue={onEditFromQueue}
          onReorderQueue={onReorderQueue}
          autoOpenFileEnabled={autoOpenFileEnabled}
          onRequestEnableFileContext={handleRequestEnableFileContext}
          selectedModel={selectedModel}
        />

        {/* Input area */}
        <div
          ref={editableWrapperRef}
          className="input-editable-wrapper"
          style={editableWrapperStyle}
        >
          <div
            ref={editableRef}
            className="input-editable"
            contentEditable={!disabled}
            spellCheck={false}
            data-placeholder={placeholder}
            data-completion-suffix={inlineCompletion.suffix || ''}
            onInput={() => {
              // Don't pass browser's isComposing — it's unreliable in JCEF.
              // isComposingRef (set by compositionStart/End + keyCode 229) is the
              // sole source of truth for IME state.
              handleInput();
            }}
            onKeyDown={handleKeyDown}
            onKeyUp={handleKeyUp}
            onBeforeInput={(e) => {
              const inputType =
                'inputType' in e.nativeEvent
                  ? (e.nativeEvent as InputEvent).inputType
                  : undefined;
              if (inputType === 'insertParagraph') {
                e.preventDefault();
                // If item was just selected in completion menu with enter, don't send message
                if (completionSelectedRef.current) {
                  completionSelectedRef.current = false;
                  return;
                }
                // Don't send message when completion menu is open
                if (
                  fileCompletion.isOpen ||
                  commandCompletion.isOpen ||
                  agentCompletion.isOpen ||
                  promptCompletion.isOpen ||
                  dollarCommandCompletion.isOpen
                ) {
                  return;
                }
                // Only allow submit when not loading and not in IME composition
                if (!isLoading && !isComposingRef.current) {
                  handleSubmit();
                }
              }
              // Fix: Remove delete key special handling during IME
              // Let browser naturally handle delete operations, sync state uniformly after compositionend
            }}
            onCompositionStart={handleCompositionStart}
            onCompositionEnd={handleCompositionEnd}
            onPaste={handlePaste}
            onDragOver={handleDragOver}
            onDrop={handleDrop}
            onContextMenu={ctxMenu.open}
            suppressContentEditableWarning
          />
          {ctxMenu.visible && (
            <ContextMenu
              x={ctxMenu.x}
              y={ctxMenu.y}
              onClose={ctxMenu.close}
              items={[
                { label: t('contextMenu.copy', 'Copy'), action: () => copySelection(ctxMenu.savedRange, ctxMenu.selectedText), disabled: !ctxMenu.hasSelection },
                { label: t('contextMenu.cut', 'Cut'), action: handleCtxMenuCut, disabled: !ctxMenu.hasSelection },
                { label: t('contextMenu.paste', 'Paste'), action: () => { if (editableRef.current) { pasteAtCursor(ctxMenu.savedRange, editableRef.current, handleInput); } } },
                { separator: true },
                { label: t('contextMenu.newline', 'Insert Newline'), action: () => { if (editableRef.current) { insertNewline(ctxMenu.savedRange, editableRef.current); handleInput(); } } },
              ]}
            />
          )}
        </div>

        <ChatInputBoxFooter
          disabled={disabled}
          hasInputContent={hasContent || attachments.length > 0}
          isLoading={isLoading}
          isEnhancing={isEnhancing}
          selectedModel={selectedModel}
          selectedModelIdentifier={selectedModelIdentifier}
          modelSelectOpenSignal={modelSelectOpenSignal}
          permissionMode={permissionMode}
          currentProvider={currentProvider}
          dshPreset={dshPreset}
          onDshPresetChange={onDshPresetChange}
          reasoningEffort={reasoningEffort}
          sessionThinkingAvailable={sessionThinkingAvailable}
          codexFastMode={codexFastMode}
          onSubmit={handleSubmit}
          onStop={onStop}
          onModeSelect={handleModeSelect}
          onModelSelect={handleModelSelect}
          onProviderSelect={onProviderSelect}
          onReasoningChange={onReasoningChange}
          onCodexFastModeChange={onCodexFastModeChange}
          onEnhancePrompt={handleEnhancePrompt}
          showThinkingEnabled={showThinkingEnabled}
          onShowThinkingEnabledChange={onShowThinkingEnabledChange}
          streamingEnabled={streamingEnabled}
          onStreamingEnabledChange={onStreamingEnabledChange}
          selectedAgent={selectedAgent}
          onAgentSelect={(agent) => onAgentSelect?.(agent)}
          onOpenAgentSettings={onOpenAgentSettings}
          onAddModel={onOpenModelSettings}
          onClearAgent={() => onAgentSelect?.(null)}
          onOpenCliSettings={onOpenCliSettings}
          fileCompletion={fileCompletion}
          commandCompletion={commandCompletion}
          agentCompletion={agentCompletion}
          promptCompletion={promptCompletion}
          dollarCommandCompletion={dollarCommandCompletion}
          tooltip={tooltip}
          promptEnhancer={{
            isOpen: showEnhancerDialog,
            isLoading: isEnhancing,
            originalPrompt,
            enhancedPrompt,
            onUseEnhanced: handleUseEnhancedPrompt,
            onKeepOriginal: handleKeepOriginalPrompt,
            onClose: handleCloseEnhancerDialog,
          }}
          t={t}
        />
      </div>
    );
  }
));

// Display name for React DevTools
ChatInputBox.displayName = 'ChatInputBox';
