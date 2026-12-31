import { describe, expect, it } from 'bun:test';
import type { ConnectionItem, DialerInfo, HistoryPoint, ProxyItem } from '~/types/calibox';
import {
  createSnapshotThrottler,
  reconcileConnectionRows,
  reconcileNow,
  reconcileTotals,
} from '~/utils/connections';
import { clampTipX, createHoverIndexController, createTipController } from '~/utils/historyTip';
import {
  applyGroupDelays,
  applyProxyDelay,
  createRefreshCoalescer,
  foldedNodeGroupsEqual,
  isGroupGridEqual,
  reconcileDialers,
  reconcileProxies,
} from '~/utils/nodesState';
import type { FoldedNodeGroup } from '~/utils/relayNames';

function makeConn(id: string, upload: number, download: number, start = '2026-06-01T00:00:00Z'): ConnectionItem {
  return {
    id,
    upload,
    download,
    start,
    chains: ['HK-01', 'Proxy'],
    rule: 'DOMAIN-SUFFIX',
    rulePayload: 'example.com',
    metadata: {
      network: 'tcp',
      type: 'Mixed',
      sourceIP: '127.0.0.1',
      destinationIP: '93.184.216.34',
      sourcePort: '51234',
      destinationPort: '443',
      host: 'example.com',
      process: 'curl',
    },
  };
}

function makeProxy(name: string, delay?: number, extra?: Partial<ProxyItem>): ProxyItem {
  return {
    name,
    type: 'VLESS',
    history: delay !== undefined ? [{ time: '2026-06-01T00:00:00Z', delay }] : [],
    ...extra,
  };
}

function makeDialer(name: string, now: string): DialerInfo {
  return {
    name,
    default: 'DIRECT',
    override: null,
    selected: now,
    now,
    groups: [{ name: 'Proxy', all: ['HK-01', 'JP-01'], now: 'HK-01' }],
  };
}

function createFakeTimers() {
  let nextId = 1;
  const tasks = new Map<number, { fn: () => void; ms: number }>();
  return {
    schedule(fn: () => void, ms: number): number {
      const id = nextId++;
      tasks.set(id, { fn, ms });
      return id;
    },
    cancel(id: number): void {
      tasks.delete(id);
    },
    pendingCount(): number {
      return tasks.size;
    },
    flushAll(): void {
      const entries = [...tasks.entries()];
      tasks.clear();
      for (const [, task] of entries) task.fn();
    },
  };
}

describe('Node labels', () => {
  it('update when only the transport or the layer of a node changes', () => {
    const prev = { a: makeProxy('a', 38, { transport: 'reality', layer: 'l4ut' }) };
    for (const change of [{ transport: 'adtp-udp' }, { layer: 'l4t' }]) {
      const next = { a: { ...prev.a, ...change } };
      expect(reconcileProxies(prev, next).a).toBe(next.a);
    }
  });
});

describe('Connections render throttling and row reconciliation', () => {
  it('commits at most once per second and cancels pending commits on clear (pause)', () => {
    const timers = createFakeTimers();
    const committed: Array<{ value: string; at: number }> = [];
    const throttler = createSnapshotThrottler<string>(
      1000,
      (value, at) => committed.push({ value, at }),
      timers.schedule,
      timers.cancel,
    );

    throttler.push('snap-1', 1000);
    expect(committed).toEqual([{ value: 'snap-1', at: 1000 }]);

    throttler.push('snap-2', 1200);
    throttler.push('snap-3', 1500);
    throttler.push('snap-4', 1800);
    expect(committed.length).toBe(1);
    expect(timers.pendingCount()).toBe(1);

    timers.flushAll();
    expect(committed).toEqual([
      { value: 'snap-1', at: 1000 },
      { value: 'snap-4', at: 1800 },
    ]);

    throttler.push('snap-5', 2100);
    expect(timers.pendingCount()).toBe(1);
    throttler.clear();
    expect(timers.pendingCount()).toBe(0);
    timers.flushAll();
    expect(committed.length).toBe(2);
  });

  it('reuses unchanged row references and returns prev array on no-op snapshot', () => {
    const c1 = makeConn('c1', 100, 200);
    const c2 = makeConn('c2', 300, 400);
    const first = reconcileConnectionRows([], [c1, c2], new Map(), 1000, 0);
    expect(first.rows.length).toBe(2);

    const unchanged = reconcileConnectionRows(first.rows, [makeConn('c1', 100, 200), makeConn('c2', 300, 400)], first.bytes, 2000, 1000);
    expect(unchanged.rows).toBe(first.rows);
    expect(unchanged.rows[0]).toBe(first.rows[0]);
    expect(unchanged.rows[1]).toBe(first.rows[1]);

    const partial = reconcileConnectionRows(unchanged.rows, [makeConn('c1', 100, 200), makeConn('c2', 300, 900)], unchanged.bytes, 3000, 2000);
    expect(partial.rows).not.toBe(unchanged.rows);
    expect(partial.rows[0]).toBe(unchanged.rows[0]);
    expect(partial.rows[1]).not.toBe(unchanged.rows[1]);
    expect(partial.rows[1].down).toBe(500);
  });

  it('skips no-op totals and now updates', () => {
    const prevTotals = { up: 1024, down: 4096 };
    expect(reconcileTotals(prevTotals, 1024, 4096)).toBe(prevTotals);
    expect(reconcileTotals(prevTotals, 1024, 8192)).toEqual({ up: 1024, down: 8192 });

    expect(reconcileNow(5000, 6000, false)).toBe(5000);
    expect(reconcileNow(5100, 5900, true)).toBe(5100);
    expect(reconcileNow(5100, 6100, true)).toBe(6100);
  });
});

describe('HistoryCharts isolated tooltip and hover controllers', () => {
  it('notifies only tooltip subscribers and suppresses identical updates', () => {
    const controller = createTipController();
    let notifications = 0;
    const unsub = controller.subscribe(() => {
      notifications += 1;
    });
    const pt: HistoryPoint = { start: '2026-06-01T00:00:00Z', upload: 10, download: 20, connections: 3 };

    controller.set({ x: 100, y: 50, title: 'Jun 1 00:00', point: pt });
    expect(notifications).toBe(1);
    expect(controller.getSnapshot()?.title).toBe('Jun 1 00:00');

    controller.set({ x: 100, y: 50, title: 'Jun 1 00:00', point: pt });
    expect(notifications).toBe(1);

    controller.set({ x: 140, y: 50, title: 'Jun 1 01:00', point: pt });
    expect(notifications).toBe(2);

    controller.hide();
    expect(notifications).toBe(3);
    expect(controller.getSnapshot()).toBeNull();

    controller.hide();
    expect(notifications).toBe(3);
    unsub();
  });

  it('suppresses no-op hover index updates and clamps tooltip x coordinate', () => {
    const hover = createHoverIndexController();
    let notifications = 0;
    hover.subscribe(() => {
      notifications += 1;
    });

    hover.set(null);
    expect(notifications).toBe(0);
    hover.set(4);
    hover.set(4);
    expect(notifications).toBe(1);
    hover.set(5);
    expect(notifications).toBe(2);

    expect(clampTipX(10, 400)).toBe(80);
    expect(clampTipX(390, 400)).toBe(320);
    expect(clampTipX(200, 400)).toBe(200);
  });
});

describe('Nodes refresh coalescing, delay patching, and structural sharing', () => {
  it('coalesces refreshes during testAll hold and debounces bursty requests', async () => {
    const timers = createFakeTimers();
    let flushes = 0;
    const coalescer = createRefreshCoalescer(
      350,
      async () => {
        flushes += 1;
      },
      timers.schedule,
      timers.cancel,
    );

    coalescer.hold();
    for (let i = 0; i < 6; i++) coalescer.request();
    expect(flushes).toBe(0);
    expect(timers.pendingCount()).toBe(0);

    await coalescer.release();
    expect(flushes).toBe(1);

    coalescer.request();
    coalescer.request();
    coalescer.request();
    expect(timers.pendingCount()).toBe(1);
    timers.flushAll();
    expect(flushes).toBe(2);

    coalescer.request();
    coalescer.cancel();
    timers.flushAll();
    expect(flushes).toBe(2);
  });

  it('applies group and node delays immediately while preserving untouched proxy references', () => {
    const initial: Record<string, ProxyItem> = {
      GroupA: { name: 'GroupA', type: 'Selector', all: ['HK-01', 'HK-02'], now: 'HK-01' },
      GroupB: { name: 'GroupB', type: 'Selector', all: ['JP-01'], now: 'JP-01' },
      'HK-01': makeProxy('HK-01', 120),
      'HK-02': makeProxy('HK-02', 200),
      'JP-01': makeProxy('JP-01', 80),
    };

    const afterGroup = applyGroupDelays(initial, { 'HK-01': 55, 'HK-02': 90 }, '2026-06-01T00:01:00Z');
    expect(afterGroup).not.toBe(initial);
    expect(afterGroup!['HK-01'].history?.at(-1)?.delay).toBe(55);
    expect(afterGroup!['HK-02'].history?.at(-1)?.delay).toBe(90);
    expect(afterGroup!['JP-01']).toBe(initial['JP-01']);
    expect(afterGroup!.GroupB).toBe(initial.GroupB);

    const noOp = applyGroupDelays(afterGroup, { 'HK-01': 55 }, '2026-06-01T00:01:00Z');
    expect(noOp).toBe(afterGroup);

    const afterSingle = applyProxyDelay(afterGroup, 'JP-01', 64, '2026-06-01T00:02:00Z');
    expect(afterSingle!['JP-01'].history?.at(-1)?.delay).toBe(64);
    expect(afterSingle!['HK-01']).toBe(afterGroup!['HK-01']);
  });

  it('reconciles proxies and dialers with structural sharing and isolates unrelated open groups', () => {
    const prevProxies: Record<string, ProxyItem> = {
      GroupA: { name: 'GroupA', type: 'Selector', all: ['HK-01'], now: 'HK-01' },
      GroupB: { name: 'GroupB', type: 'Selector', all: ['JP-01'], now: 'JP-01' },
      'HK-01': makeProxy('HK-01', 100),
      'JP-01': makeProxy('JP-01', 80),
    };
    const sameProxies: Record<string, ProxyItem> = {
      GroupA: { name: 'GroupA', type: 'Selector', all: ['HK-01'], now: 'HK-01' },
      GroupB: { name: 'GroupB', type: 'Selector', all: ['JP-01'], now: 'JP-01' },
      'HK-01': makeProxy('HK-01', 100),
      'JP-01': makeProxy('JP-01', 80),
    };
    expect(reconcileProxies(prevProxies, sameProxies)).toBe(prevProxies);

    const updatedProxies = reconcileProxies(prevProxies, {
      ...sameProxies,
      'HK-01': makeProxy('HK-01', 42),
    });
    expect(updatedProxies).not.toBe(prevProxies);
    expect(updatedProxies['HK-01']).not.toBe(prevProxies['HK-01']);
    expect(updatedProxies['JP-01']).toBe(prevProxies['JP-01']);
    expect(updatedProxies.GroupB).toBe(prevProxies.GroupB);

    const prevDialers = { 'JP-01': makeDialer('JP-01', 'DIRECT') };
    expect(reconcileDialers(prevDialers, { 'JP-01': makeDialer('JP-01', 'DIRECT') })).toBe(prevDialers);

    const listB: FoldedNodeGroup[] = [{ key: 'JP-01', base: 'JP-01', primary: 'JP-01', variants: [{ name: 'JP-01', tag: null }] }];
    const listBCopy: FoldedNodeGroup[] = [{ key: 'JP-01', base: 'JP-01', primary: 'JP-01', variants: [{ name: 'JP-01', tag: null }] }];
    expect(foldedNodeGroupsEqual(listB, listBCopy)).toBe(true);

    // Testing GroupA or updating HK-01 does not invalidate open GroupB
    expect(
      isGroupGridEqual(
        updatedProxies.GroupB,
        listB,
        prevProxies,
        updatedProxies,
        prevDialers,
        prevDialers,
        new Set<string>(),
        new Set<string>(['GroupA', 'HK-01']),
      ),
    ).toBe(true);

    // Testing JP-01 invalidates open GroupB
    expect(
      isGroupGridEqual(
        updatedProxies.GroupB,
        listB,
        prevProxies,
        updatedProxies,
        prevDialers,
        prevDialers,
        new Set<string>(),
        new Set<string>(['JP-01']),
      ),
    ).toBe(false);
  });
});
