import { useImperativeHandle } from 'react';
import type { ForwardedRef, MutableRefObject } from 'react';
import type { Attachment, ChatInputBoxHandle, FileTagInfo } from '../types.js';



/**
 * useChatInputImperativeHandle - Exposes an imperative API for the input box
 *
 * Keeps the parent API stable without forcing additional re-renders.
 */
export function useChatInputImperativeHandle({
  ref,
  editableRef,
  getTextContent,
  invalidateCache,
  isExternalUpdateRef,
  setHasContent,
  adjustHeight,
  focusInput,
  clearInput,
  hasContent,
  extractFileTags,
  applyFileTags,
  openModelSelect,
  addAttachments,
}: {
  ref: ForwardedRef<ChatInputBoxHandle>;
  editableRef: MutableRefObject<HTMLDivElement | null>;
  getTextContent: () => string;
  invalidateCache: () => void;
  isExternalUpdateRef: MutableRefObject<boolean>;
  setHasContent: (has: boolean) => void;
  adjustHeight: () => void;
  focusInput: () => void;
  clearInput: () => void;
  hasContent: boolean;
  extractFileTags: () => FileTagInfo[];
  applyFileTags: (tags: FileTagInfo[]) => void;
  openModelSelect: () => void;
  addAttachments: (attachments: Attachment[]) => void;
}): void {
  useImperativeHandle(
    ref,
    () => ({
      getValue: () => {
        invalidateCache();
        return getTextContent();
      },
      setValue: (newValue: string) => {
        if (!editableRef.current) return;
        isExternalUpdateRef.current = true;
        editableRef.current.innerText = newValue;
        setHasContent(!!newValue.trim());
        adjustHeight();
        invalidateCache();

        if (newValue) {
          const range = document.createRange();
          const selection = window.getSelection();
          if (!selection) return;

          range.selectNodeContents(editableRef.current);
          range.collapse(false);
          selection.removeAllRanges();
          selection.addRange(range);
        }
      },
      focus: focusInput,
      clear: clearInput,
      hasContent: () => hasContent,
      getFileTags: extractFileTags,
      applyFileTags,
      openModelSelect,
      addAttachments,
    }),
    [
      getTextContent,
      invalidateCache,
      editableRef,
      isExternalUpdateRef,
      setHasContent,
      adjustHeight,
      focusInput,
      clearInput,
      hasContent,
      extractFileTags,
      applyFileTags,
      openModelSelect,
      addAttachments,
    ]
  );
}
