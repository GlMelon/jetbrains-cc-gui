import { memo, useCallback } from 'react';
import type { TFunction } from 'i18next';
import { MessageItem } from './MessageItem/MessageItem';
import { getMessageKey } from '../utils/messageUtils';
import type { ClaudeMessage, ClaudeContentBlock, ToolResultBlock } from '../types';
import type { AvatarConfig } from '../types/avatar';
import type { HistoryDirectorySelection } from '../hooks/useHistoryDirectory';

/**
 * 历史轮预览(B2 跨分页提问导航):seek 回的一轮以独立只读块渲染在主列表上方,
 * 不动主列表与分页游标。渲染完全复用 {@link MessageItem} 管线(思考/工具/回执
 * 归属同主列表);key 用隔离索引区间,避免与主列表 fallback key 冲突。
 */

/** 预览内工具回执查找:与 useChatComputations.findToolResult 同逻辑,范围限定本轮消息。 */
function findPreviewToolResult(
  messages: unknown[],
  toolId: string | undefined,
): ToolResultBlock | null {
  if (!toolId) return null;
  for (const candidate of messages) {
    if (!candidate || typeof candidate !== 'object') continue;
    const raw = (candidate as { raw?: unknown }).raw;
    if (!raw || typeof raw === 'string') continue;
    const holder = raw as { content?: unknown; message?: { content?: unknown } };
    const blocks = holder.content ?? holder.message?.content;
    if (!Array.isArray(blocks)) continue;
    const hit = blocks.find(
      (block): block is ToolResultBlock =>
        Boolean(block) &&
        (block as { type?: unknown }).type === 'tool_result' &&
        (block as { tool_use_id?: unknown }).tool_use_id === toolId,
    );
    if (hit) return hit;
  }
  return null;
}

interface HistoryTurnProps {
  selection: HistoryDirectorySelection;
  /** 1-based 序号(目录中第几个更早提问),用于返回按钮文案。 */
  ordinal: number;
  onReturn: () => void;
  t: TFunction;
  getMessageText: (message: ClaudeMessage) => string;
  getContentBlocks: (message: ClaudeMessage) => ClaudeContentBlock[];
  extractMarkdownContent: (message: ClaudeMessage) => string;
  currentProvider?: string;
  detailedOutputEnabled?: boolean;
  typewriterEnabled?: boolean;
  avatarConfig?: AvatarConfig | null;
}

export const HistoryTurn = memo(function HistoryTurn({
  selection,
  ordinal,
  onReturn,
  t,
  getMessageText,
  getContentBlocks,
  extractMarkdownContent,
  currentProvider,
  detailedOutputEnabled = false,
  typewriterEnabled = true,
  avatarConfig,
}: HistoryTurnProps) {
  const messages = selection.messages as ClaudeMessage[];
  const findToolResult = useCallback(
    (toolId: string | undefined) => findPreviewToolResult(selection.messages, toolId),
    [selection.messages],
  );

  return (
    <section className="history-turn">
      {messages.map((message, index) => {
        const messageKey = getMessageKey(message, 100_000 + index);
        return (
          <MessageItem
            key={messageKey}
            message={message}
            messageIndex={index}
            messageKey={messageKey}
            isLast={index === messages.length - 1}
            streamingActive={false}
            isThinking={false}
            t={t}
            getMessageText={getMessageText}
            getContentBlocks={getContentBlocks}
            findToolResult={findToolResult}
            extractMarkdownContent={extractMarkdownContent}
            currentProvider={currentProvider}
            detailedOutputEnabled={detailedOutputEnabled}
            typewriterEnabled={typewriterEnabled}
            avatarConfig={avatarConfig}
            loadingStartTime={null}
          />
        );
      })}
      <div className="history-turn-footer">
        <button type="button" className="history-turn-return" onClick={onReturn}>
          <span className="codicon codicon-arrow-up" aria-hidden="true" />
          {t('chat.directory.return', { number: ordinal })}
        </button>
      </div>
    </section>
  );
});
