import type { DialerInfo, ProxyItem } from '~/types/calibox';
import type { FoldedNodeGroup } from '~/utils/relayNames';

function stringArrayEqual(a: string[] | undefined, b: string[] | undefined): boolean {
  if (a === b) return true;
  if (!a || !b || a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

export function proxyItemEqual(a: ProxyItem, b: ProxyItem): boolean {
  if (a === b) return true;
  if (
    a.name !== b.name ||
    a.type !== b.type ||
    a.now !== b.now ||
    a.hidden !== b.hidden ||
    a.fixed !== b.fixed ||
    a.udp !== b.udp ||
    a.layer !== b.layer ||
    a.transport !== b.transport ||
    a['switch-behavior'] !== b['switch-behavior'] ||
    !stringArrayEqual(a.all, b.all)
  ) {
    return false;
  }
  const ah = a.history;
  const bh = b.history;
  if (ah === bh) return true;
  if (!ah || !bh || ah.length !== bh.length) return false;
  for (let i = 0; i < ah.length; i++) {
    if (ah[i].time !== bh[i].time || ah[i].delay !== bh[i].delay) return false;
  }
  return true;
}

export function reconcileProxies(
  prev: Record<string, ProxyItem> | null,
  next: Record<string, ProxyItem>,
): Record<string, ProxyItem> {
  if (!prev) return next;
  const nextKeys = Object.keys(next);
  const prevKeys = Object.keys(prev);
  let changed = nextKeys.length !== prevKeys.length;
  const merged: Record<string, ProxyItem> = {};

  for (let i = 0; i < nextKeys.length; i++) {
    const key = nextKeys[i];
    const prevItem = prev[key];
    const nextItem = next[key];
    if (prevItem && proxyItemEqual(prevItem, nextItem)) {
      merged[key] = prevItem;
    } else {
      merged[key] = nextItem;
      changed = true;
    }
  }

  return changed ? merged : prev;
}

export function dialerInfoEqual(a: DialerInfo, b: DialerInfo): boolean {
  if (a === b) return true;
  if (
    a.name !== b.name ||
    a.default !== b.default ||
    a.override !== b.override ||
    a.selected !== b.selected ||
    a.now !== b.now ||
    a.locked !== b.locked ||
    !stringArrayEqual(a.candidates, b.candidates) ||
    a.groups.length !== b.groups.length
  ) {
    return false;
  }
  for (let i = 0; i < a.groups.length; i++) {
    const ag = a.groups[i];
    const bg = b.groups[i];
    if (ag.name !== bg.name || ag.now !== bg.now || !stringArrayEqual(ag.all, bg.all)) {
      return false;
    }
  }
  return true;
}

export function reconcileDialers(
  prev: Record<string, DialerInfo>,
  next: Record<string, DialerInfo>,
): Record<string, DialerInfo> {
  const nextKeys = Object.keys(next);
  const prevKeys = Object.keys(prev);
  let changed = nextKeys.length !== prevKeys.length;
  const merged: Record<string, DialerInfo> = {};

  for (let i = 0; i < nextKeys.length; i++) {
    const key = nextKeys[i];
    const prevItem = prev[key];
    const nextItem = next[key];
    if (prevItem && dialerInfoEqual(prevItem, nextItem)) {
      merged[key] = prevItem;
    } else {
      merged[key] = nextItem;
      changed = true;
    }
  }

  return changed ? merged : prev;
}

function patchProxyDelay(item: ProxyItem, delay: number, time: string): ProxyItem {
  const prevHistory = item.history ?? [];
  const last = prevHistory[prevHistory.length - 1];
  if (last && last.delay === delay && last.time === time) return item;
  const nextHistory = prevHistory.length >= 10
    ? [...prevHistory.slice(prevHistory.length - 9), { time, delay }]
    : [...prevHistory, { time, delay }];
  return { ...item, history: nextHistory };
}

export function applyProxyDelay(
  prev: Record<string, ProxyItem> | null,
  name: string,
  delay: number,
  time: string,
): Record<string, ProxyItem> | null {
  if (!prev) return prev;
  const existing = prev[name];
  if (!existing) return prev;
  const updated = patchProxyDelay(existing, delay, time);
  if (updated === existing) return prev;
  return { ...prev, [name]: updated };
}

export function applyGroupDelays(
  prev: Record<string, ProxyItem> | null,
  delays: Record<string, number>,
  time: string,
): Record<string, ProxyItem> | null {
  if (!prev) return prev;
  let next: Record<string, ProxyItem> | null = null;
  for (const [name, delay] of Object.entries(delays)) {
    if (typeof delay !== 'number') continue;
    const existing = prev[name];
    if (!existing) continue;
    const updated = patchProxyDelay(existing, delay, time);
    if (updated !== existing) {
      if (!next) next = { ...prev };
      next[name] = updated;
    }
  }
  return next ?? prev;
}

export function foldedNodeGroupsEqual(a: FoldedNodeGroup[], b: FoldedNodeGroup[]): boolean {
  if (a === b) return true;
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    const ga = a[i];
    const gb = b[i];
    if (
      ga.key !== gb.key ||
      ga.base !== gb.base ||
      ga.primary !== gb.primary ||
      ga.variants.length !== gb.variants.length
    ) {
      return false;
    }
    for (let j = 0; j < ga.variants.length; j++) {
      if (ga.variants[j].name !== gb.variants[j].name || ga.variants[j].tag !== gb.variants[j].tag) {
        return false;
      }
    }
  }
  return true;
}

function sameProxyChain(
  name: string,
  prevProxies: Record<string, ProxyItem>,
  nextProxies: Record<string, ProxyItem>,
): boolean {
  let curName: string | undefined = name;
  for (let depth = 0; curName && depth < 8; depth++) {
    const prevItem: ProxyItem | undefined = prevProxies[curName];
    const nextItem: ProxyItem | undefined = nextProxies[curName];
    if (prevItem !== nextItem) return false;
    curName = nextItem?.now;
  }
  return true;
}

export function isGroupGridEqual(
  group: ProxyItem,
  list: FoldedNodeGroup[],
  prevProxies: Record<string, ProxyItem>,
  nextProxies: Record<string, ProxyItem>,
  prevDialers: Record<string, DialerInfo>,
  nextDialers: Record<string, DialerInfo>,
  prevTesting: ReadonlySet<string>,
  nextTesting: ReadonlySet<string>,
): boolean {
  if (prevProxies[group.name] !== nextProxies[group.name]) return false;
  for (let i = 0; i < list.length; i++) {
    const variants = list[i].variants;
    for (let j = 0; j < variants.length; j++) {
      const name = variants[j].name;
      if (prevTesting.has(name) !== nextTesting.has(name)) return false;
      if (prevDialers[name] !== nextDialers[name]) return false;
      if (!sameProxyChain(name, prevProxies, nextProxies)) return false;
    }
  }
  return true;
}

export interface RefreshCoalescer {
  request: () => void;
  hold: () => void;
  release: () => Promise<void>;
  cancel: () => void;
}

export function createRefreshCoalescer(
  delayMs: number,
  flush: () => Promise<void>,
  schedule: (fn: () => void, ms: number) => number,
  cancelTimer: (id: number) => void,
): RefreshCoalescer {
  let holds = 0;
  let dirty = false;
  let timer: number | null = null;

  const clearPendingTimer = () => {
    if (timer !== null) {
      cancelTimer(timer);
      timer = null;
    }
  };

  const runFlush = (): Promise<void> => {
    clearPendingTimer();
    if (!dirty) return Promise.resolve();
    dirty = false;
    return flush();
  };

  return {
    request() {
      dirty = true;
      if (holds > 0) return;
      clearPendingTimer();
      timer = schedule(() => {
        timer = null;
        void runFlush();
      }, delayMs);
    },
    hold() {
      holds += 1;
      clearPendingTimer();
    },
    release() {
      if (holds > 0) holds -= 1;
      if (holds === 0 && dirty) {
        return runFlush();
      }
      return Promise.resolve();
    },
    cancel() {
      dirty = false;
      holds = 0;
      clearPendingTimer();
    },
  };
}
