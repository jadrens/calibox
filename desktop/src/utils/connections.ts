import type { ConnectionItem } from '~/types/calibox';

export type ConnectionRow = ConnectionItem & {
  up: number;
  down: number;
  startMs: number;
};

export interface ConnectionTotals {
  up: number;
  down: number;
}

export const hostOf = ({ metadata: m }: ConnectionItem): string =>
  m.sniffHost || m.host || m.destinationIP;

export const ruleText = (c: ConnectionItem): string =>
  [c.rule, c.rulePayload].filter(Boolean).join(' · ') || '—';

export function connectionMatches(c: ConnectionRow, q: string): boolean {
  const m = c.metadata;
  if (
    m.host?.toLowerCase().includes(q) ||
    m.sniffHost?.toLowerCase().includes(q) ||
    m.destinationIP?.toLowerCase().includes(q) ||
    m.process?.toLowerCase().includes(q) ||
    m.protocol?.toLowerCase().includes(q) ||
    m.asName?.toLowerCase().includes(q) ||
    c.rule?.toLowerCase().includes(q) ||
    c.rulePayload?.toLowerCase().includes(q)
  ) {
    return true;
  }
  for (let i = 0; i < c.chains.length; i++) {
    if (c.chains[i].toLowerCase().includes(q)) return true;
  }
  return false;
}

export function connectionRowEqual(a: ConnectionRow, b: ConnectionRow): boolean {
  if (a === b) return true;
  if (
    a.id !== b.id ||
    a.upload !== b.upload ||
    a.download !== b.download ||
    a.up !== b.up ||
    a.down !== b.down ||
    a.start !== b.start ||
    a.startMs !== b.startMs ||
    a.rule !== b.rule ||
    a.rulePayload !== b.rulePayload ||
    a.chains.length !== b.chains.length
  ) {
    return false;
  }
  for (let i = 0; i < a.chains.length; i++) {
    if (a.chains[i] !== b.chains[i]) return false;
  }
  const am = a.metadata;
  const bm = b.metadata;
  return (
    am.network === bm.network &&
    am.type === bm.type &&
    am.sourceIP === bm.sourceIP &&
    am.destinationIP === bm.destinationIP &&
    am.remoteDestination === bm.remoteDestination &&
    am.sourcePort === bm.sourcePort &&
    am.destinationPort === bm.destinationPort &&
    am.host === bm.host &&
    am.process === bm.process &&
    am.processPath === bm.processPath &&
    am.sniffHost === bm.sniffHost &&
    am.protocol === bm.protocol &&
    am.user === bm.user &&
    am.uid === bm.uid &&
    am.gid === bm.gid &&
    am.mark === bm.mark &&
    am.asn === bm.asn &&
    am.asName === bm.asName
  );
}

export function reconcileConnectionRows(
  prevRows: ConnectionRow[],
  list: ConnectionItem[],
  prevBytes: ReadonlyMap<string, [number, number]>,
  at: number,
  before: number,
): { rows: ConnectionRow[]; bytes: Map<string, [number, number]> } {
  const seconds = Math.max(0.2, (at - before) / 1000);
  const prevById = new Map<string, ConnectionRow>();
  for (let i = 0; i < prevRows.length; i++) {
    prevById.set(prevRows[i].id, prevRows[i]);
  }

  const nextBytes = new Map<string, [number, number]>();
  const nextRows: ConnectionRow[] = [];
  let changed = list.length !== prevRows.length;

  for (let i = 0; i < list.length; i++) {
    const c = list[i];
    const old = prevBytes.get(c.id);
    nextBytes.set(c.id, [c.upload, c.download]);
    const prev = prevById.get(c.id);
    const candidate: ConnectionRow = {
      ...c,
      up: old ? Math.max(0, (c.upload - old[0]) / seconds) : 0,
      down: old ? Math.max(0, (c.download - old[1]) / seconds) : 0,
      startMs: prev && prev.start === c.start ? prev.startMs : Date.parse(c.start) || 0,
    };
    if (prev && connectionRowEqual(prev, candidate)) {
      nextRows.push(prev);
      if (!changed && prevRows[i] !== prev) changed = true;
    } else {
      nextRows.push(candidate);
      changed = true;
    }
  }

  return {
    rows: changed ? nextRows : prevRows,
    bytes: nextBytes,
  };
}

export function reconcileTotals(
  prev: ConnectionTotals,
  nextUp: number,
  nextDown: number,
): ConnectionTotals {
  if (prev.up === nextUp && prev.down === nextDown) return prev;
  return { up: nextUp, down: nextDown };
}

export function reconcileNow(prev: number, nextAt: number, hasActiveRows: boolean): number {
  if (!hasActiveRows) return prev;
  if (Math.floor(prev / 1000) === Math.floor(nextAt / 1000)) return prev;
  return nextAt;
}

export interface SnapshotThrottler<T> {
  push: (value: T, now: number) => void;
  clear: () => void;
}

export function createSnapshotThrottler<T>(
  minIntervalMs: number,
  onCommit: (value: T, at: number) => void,
  schedule: (fn: () => void, ms: number) => number,
  cancel: (id: number) => void,
): SnapshotThrottler<T> {
  let lastCommitAt = 0;
  let timer: number | null = null;
  let pending: { value: T; at: number } | null = null;

  const commit = (value: T, at: number) => {
    lastCommitAt = at;
    pending = null;
    onCommit(value, at);
  };

  return {
    push(value: T, now: number) {
      if (lastCommitAt === 0 || now - lastCommitAt >= minIntervalMs) {
        if (timer !== null) {
          cancel(timer);
          timer = null;
        }
        commit(value, now);
        return;
      }
      pending = { value, at: now };
      if (timer === null) {
        const delay = Math.max(0, minIntervalMs - (now - lastCommitAt));
        timer = schedule(() => {
          timer = null;
          if (pending) {
            const { value: v, at } = pending;
            commit(v, at);
          }
        }, delay);
      }
    },
    clear() {
      pending = null;
      if (timer !== null) {
        cancel(timer);
        timer = null;
      }
    },
  };
}
