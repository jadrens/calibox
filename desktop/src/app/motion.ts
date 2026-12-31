import { useReducedMotion } from 'motion/react';

/** The timings of theme.css (`--fast`, `--base`, `--slow`) in seconds, for what CSS cannot animate. */
export const FAST = 0.15;
export const BASE = 0.22;
export const SLOW = 0.34;

export const SPRING = { type: 'spring', bounce: 0.14, visualDuration: SLOW } as const;
/** For what must not swing past its end: sheets, menus, heights. */
export const SETTLE = { type: 'spring', bounce: 0, visualDuration: SLOW } as const;
export const LEAVE = { duration: FAST, ease: [0.3, 0, 0.8, 0.15] } as const;
export const NONE = { duration: 0 } as const;

/** MotionConfig only drops transforms for people who asked for less motion. This drops the rest. */
export function useTiming<T extends object>(timing: T): T | typeof NONE {
  return useReducedMotion() ? NONE : timing;
}

export function motionReduced(): boolean {
  return typeof window === 'undefined' || !window.matchMedia || window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}
