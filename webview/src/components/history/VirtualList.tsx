import type { ReactNode, UIEvent } from 'react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';

const ABSOLUTE_LAYER_BASE_STYLE: React.CSSProperties = {
  position: 'absolute',
  top: 0,
  left: 0,
  right: 0,
};

interface VirtualListProps<T> {
  items: T[];
  itemHeight: number;
  height: number;
  overscanCount?: number;
  renderItem: (item: T, index: number) => ReactNode;
  getItemKey?: (item: T, index: number) => React.Key;
  className?: string;
  /**
   * Infinite-scroll prefetch: fired when the viewport comes within
   * {@link nearBottomThreshold}px of the list bottom. Fires once per approach;
   * it re-arms only after the user scrolls back up past the threshold.
   */
  onNearBottom?: () => void;
  nearBottomThreshold?: number;
}

const VirtualList = <T,>({
  items,
  itemHeight,
  height,
  overscanCount = 3,
  renderItem,
  getItemKey,
  className,
  onNearBottom,
  nearBottomThreshold = 600,
}: VirtualListProps<T>) => {
  const [scrollTop, setScrollTop] = useState(0);
  const rafRef = useRef<number | null>(null);
  const nearBottomFiredRef = useRef(false);

  const handleScroll = useCallback((event: UIEvent<HTMLDivElement>) => {
    const target = event.currentTarget;
    if (rafRef.current) {
      cancelAnimationFrame(rafRef.current);
    }

    rafRef.current = requestAnimationFrame(() => {
      setScrollTop(target.scrollTop);
      if (onNearBottom) {
        const nearBottom =
          target.scrollTop + target.clientHeight >= target.scrollHeight - nearBottomThreshold;
        if (nearBottom && !nearBottomFiredRef.current) {
          nearBottomFiredRef.current = true;
          onNearBottom();
        } else if (!nearBottom) {
          nearBottomFiredRef.current = false;
        }
      }
    });
  }, [onNearBottom, nearBottomThreshold]);

  useEffect(() => {
    return () => {
      if (rafRef.current) {
        cancelAnimationFrame(rafRef.current);
      }
    };
  }, []);

  const { startIndex, visibleItems, offsetY } = useMemo(() => {
    const visibleStartIndex = Math.floor(scrollTop / itemHeight);
    const visibleEndIndex = Math.ceil((scrollTop + height) / itemHeight);

    const start = Math.max(0, visibleStartIndex - overscanCount);
    const end = Math.min(items.length - 1, visibleEndIndex + overscanCount);

    return {
      startIndex: start,
      visibleItems: items.slice(start, end + 1),
      offsetY: start * itemHeight,
    };
  }, [height, itemHeight, items, overscanCount, scrollTop]);

  const totalHeight = items.length * itemHeight;

  const containerStyle: React.CSSProperties = { overflowY: 'auto', height };
  const innerStyle: React.CSSProperties = { height: totalHeight, position: 'relative' };
  const layerStyle: React.CSSProperties = {
    ...ABSOLUTE_LAYER_BASE_STYLE,
    transform: `translateY(${offsetY}px)`,
    willChange: scrollTop > 0 ? 'transform' : undefined,
  };
  const itemStyle: React.CSSProperties = { height: itemHeight };

  return (
    <div
      className={className}
      onScroll={handleScroll}
      style={containerStyle}
    >
      <div style={innerStyle}>
        <div style={layerStyle}>
          {visibleItems.map((item, index) => {
            const actualIndex = startIndex + index;
            const key =
              getItemKey?.(item, actualIndex) ?? (item as { sessionId?: string })?.sessionId ?? actualIndex;

            return (
              <div key={key} style={itemStyle}>
                {renderItem(item, actualIndex)}
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
};

export default VirtualList;

