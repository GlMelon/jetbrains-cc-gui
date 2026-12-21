import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { HistoryDirectoryController, DirectoryPrompt } from '../hooks/useHistoryDirectory';

/**
 * 提问目录面板(B2 跨分页提问导航):悬浮在 messages-shell 右上,检索尚未从
 * 磁盘加载的更早提问并 seek 单轮预览。行数超过 WINDOW_THRESHOLD 时启用手工
 * 虚拟化(固定行高 + 上下 spacer),DOM 行数有界;之内自然渲染。
 * 已加载轮次的浏览走 MessageAnchorRail / ConversationSearch,不进本面板(务实版)。
 */

const WINDOW_THRESHOLD = 300;
const ROW_HEIGHT = 56;
const OVERSCAN = 12;

interface DirectoryResultsProps {
  results: DirectoryPrompt[];
  onSelect: (prompt: DirectoryPrompt) => void;
  busy: boolean;
}

/** 手工窗口化结果列表:>WINDOW_THRESHOLD 行时只挂载视口附近的行。 */
const DirectoryResults = memo(function DirectoryResults({ results, onSelect, busy }: DirectoryResultsProps) {
  const { t } = useTranslation();
  const scrollRef = useRef<HTMLDivElement>(null);
  const [viewport, setViewport] = useState(480);
  const [firstRow, setFirstRow] = useState(0);
  const windowed = results.length > WINDOW_THRESHOLD;

  useEffect(() => {
    const node = scrollRef.current;
    if (!node || !windowed) return;
    const observer = new ResizeObserver(() => setViewport(node.clientHeight));
    observer.observe(node);
    setViewport(node.clientHeight);
    return () => observer.disconnect();
  }, [windowed]);

  useEffect(() => {
    scrollRef.current?.scrollTo({ top: 0 });
    setFirstRow(0);
  }, [results]);

  if (results.length === 0) {
    return <div className="turn-directory-status">{t('chat.directory.empty')}</div>;
  }

  const renderRange = windowed
    ? {
        from: Math.max(0, firstRow - OVERSCAN),
        to: Math.min(results.length, firstRow + Math.ceil(viewport / ROW_HEIGHT) + OVERSCAN),
      }
    : { from: 0, to: results.length };
  const visible = results.slice(renderRange.from, renderRange.to);

  return (
    <div
      className="turn-directory-results"
      ref={scrollRef}
      onScroll={
        windowed
          ? (event) => {
              setFirstRow(Math.floor(event.currentTarget.scrollTop / ROW_HEIGHT));
            }
          : undefined
      }
    >
      {windowed && renderRange.from > 0 && (
        <div style={{ height: renderRange.from * ROW_HEIGHT }} aria-hidden="true" />
      )}
      {visible.map((prompt) => (
        <button
          key={prompt.id}
          type="button"
          className="turn-directory-row"
          data-row=""
          disabled={busy}
          onClick={() => onSelect(prompt)}
          title={prompt.text}
        >
          <span className="turn-directory-row-number">#{prompt.turn + 1}</span>
          <span className="turn-directory-row-text">{prompt.text.trim() || `#${prompt.turn + 1}`}</span>
        </button>
      ))}
      {windowed && renderRange.to < results.length && (
        <div style={{ height: (results.length - renderRange.to) * ROW_HEIGHT }} aria-hidden="true" />
      )}
    </div>
  );
});

interface TurnDirectoryProps {
  directory: HistoryDirectoryController;
}

export const TurnDirectory = memo(function TurnDirectory({ directory }: TurnDirectoryProps) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const rootRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  // 面板打开时聚焦搜索框;Escape / 外部 pointerdown 关闭。
  useEffect(() => {
    if (!open) return;
    inputRef.current?.focus();
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setOpen(false);
      }
    };
    const onPointerDown = (event: PointerEvent) => {
      if (rootRef.current && !rootRef.current.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    window.addEventListener('pointerdown', onPointerDown);
    return () => {
      window.removeEventListener('keydown', onKeyDown);
      window.removeEventListener('pointerdown', onPointerDown);
    };
  }, [open]);

  const results = useMemo(() => {
    const needle = query.trim().toLowerCase();
    if (!needle) return directory.earlier;
    return directory.earlier.filter((prompt) => prompt.text.toLowerCase().includes(needle));
  }, [directory.earlier, query]);

  // 索引中/失败也要露出 trigger,否则失败态无法从 UI 重试。
  if (!directory.available && directory.earlier.length === 0 && !directory.indexing && !directory.indexFailed) {
    return null;
  }

  const busy = directory.seeking;

  return (
    <div className="turn-directory" ref={rootRef} data-open={open ? 'true' : 'false'}>
      <button
        type="button"
        className="turn-directory-trigger"
        onClick={() => setOpen((prev) => !prev)}
        title={t('chat.directory.title')}
      >
        <span className="codicon codicon-search" aria-hidden="true" />
        <span>{t('chat.directory.title')}</span>
        <span className="turn-directory-count">{directory.earlier.length}</span>
      </button>
      {open && (
        <div className="turn-directory-panel">
          <input
            ref={inputRef}
            type="text"
            className="turn-directory-search"
            placeholder={t('chat.directory.search')}
            value={query}
            onChange={(event) => setQuery(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter' && results.length > 0 && !busy) {
                directory.open(results[0]);
                setOpen(false);
              }
            }}
          />
          {directory.indexing && (
            <div className="turn-directory-status">{t('chat.directory.loading')}</div>
          )}
          {!directory.indexing && directory.indexFailed && (
            <button
              type="button"
              className="turn-directory-retry"
              onClick={directory.retry}
            >
              {t('chat.directory.failed')}
            </button>
          )}
          {!directory.indexing && !directory.indexFailed && (
            <DirectoryResults
              results={results}
              busy={busy}
              onSelect={(prompt) => {
                directory.open(prompt);
                setOpen(false);
              }}
            />
          )}
        </div>
      )}
    </div>
  );
});
