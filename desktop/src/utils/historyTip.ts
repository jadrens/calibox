import type { HistoryPoint } from '~/types/calibox';

export interface ChartTip {
  x: number;
  y: number;
  title: string;
  point?: HistoryPoint;
}

export function tipEqual(a: ChartTip | null, b: ChartTip | null): boolean {
  if (a === b) return true;
  if (!a || !b) return false;
  return a.x === b.x && a.y === b.y && a.title === b.title && a.point === b.point;
}

export function clampTipX(x: number, containerWidth: number): number {
  return Math.min(Math.max(x, 80), Math.max(80, containerWidth - 80));
}

export interface TipController {
  getSnapshot: () => ChartTip | null;
  subscribe: (listener: () => void) => () => void;
  set: (next: ChartTip | null) => void;
  hide: () => void;
}

export function createTipController(): TipController {
  let current: ChartTip | null = null;
  const listeners = new Set<() => void>();

  const set = (next: ChartTip | null) => {
    if (tipEqual(current, next)) return;
    current = next;
    for (const listener of listeners) listener();
  };

  return {
    getSnapshot: () => current,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    set,
    hide: () => set(null),
  };
}

export interface HoverIndexController {
  getSnapshot: () => number | null;
  subscribe: (listener: () => void) => () => void;
  set: (next: number | null) => void;
}

export function createHoverIndexController(): HoverIndexController {
  let current: number | null = null;
  const listeners = new Set<() => void>();

  return {
    getSnapshot: () => current,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    set: (next) => {
      if (current === next) return;
      current = next;
      for (const listener of listeners) listener();
    },
  };
}
