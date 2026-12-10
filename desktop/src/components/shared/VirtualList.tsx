import type * as React from 'react';
import { useEffect, useRef, useState } from 'react';

export interface VirtualListProps<T> {
  items: readonly T[];
  itemHeight: number;
  height?: number | string;
  overscan?: number;
  className?: string;
  style?: React.CSSProperties;
  getKey?: (item: T, index: number) => string | number;
  renderItem: (item: T, index: number) => React.ReactNode;
}

const DEFAULT_VIEWPORT_HEIGHT = 600;
const DEFAULT_OVERSCAN = 6;

export function VirtualList<T>({
  items,
  itemHeight,
  height,
  overscan = DEFAULT_OVERSCAN,
  className,
  style,
  getKey,
  renderItem,
}: VirtualListProps<T>): React.JSX.Element {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const [scrollTop, setScrollTop] = useState(0);
  const [viewportHeight, setViewportHeight] = useState(() =>
    typeof height === 'number' && height > 0 ? height : DEFAULT_VIEWPORT_HEIGHT
  );

  useEffect(() => {
    const el = containerRef.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const nextHeight = entry.contentRect.height;
        if (nextHeight > 0) {
          setViewportHeight(nextHeight);
        }
      }
    });
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  const safeItemHeight = Math.max(1, itemHeight);
  const effectiveViewport = typeof height === 'number' && height > 0 ? height : viewportHeight;
  const totalHeight = items.length * safeItemHeight;
  const maxScrollTop = Math.max(0, totalHeight - effectiveViewport);
  const clampedScrollTop = Math.max(0, Math.min(scrollTop, maxScrollTop));

  const startIndex = Math.max(0, Math.floor(clampedScrollTop / safeItemHeight) - overscan);
  const endIndex = Math.min(
    items.length,
    Math.ceil((clampedScrollTop + effectiveViewport) / safeItemHeight) + overscan
  );
  const visibleItems = items.slice(startIndex, endIndex);

  return (
    <div
      ref={containerRef}
      className={className}
      style={{
        overflowY: 'auto',
        position: 'relative',
        height: height ?? '100%',
        ...style,
      }}
      onScroll={(ev) => {
        setScrollTop(ev.currentTarget.scrollTop);
      }}
    >
      <div style={{ height: totalHeight, position: 'relative', width: '100%' }}>
        <div
          style={{
            position: 'absolute',
            top: startIndex * safeItemHeight,
            left: 0,
            right: 0,
          }}
        >
          {visibleItems.map((item, offset) => {
            const index = startIndex + offset;
            const key = getKey ? getKey(item, index) : index;
            return (
              <div key={key} style={{ height: safeItemHeight, boxSizing: 'border-box' }}>
                {renderItem(item, index)}
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}
