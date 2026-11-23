import { describe, expect, it } from 'bun:test';
import type { ProxyNode, ProxyProvider } from '~/types/mihomo';
import {
  buildGroupEntries,
  computeGroupDelayPatch,
  filterGroupEntries,
  getNodeDelay,
  matchesSegments,
  orderGroupNames,
  parseProviders,
  PROVIDERS_TAB_KEY,
  resolveActiveTabSelection,
  resolveLeafNode,
} from './utils';

function makeNode(overrides: Partial<ProxyNode> & { name: string; type: string }): ProxyNode {
  return {
    history: [],
    ...overrides,
  };
}

describe('matchesSegments', () => {
  it('uses AND-search across all segments (case-insensitive)', () => {
    expect(matchesSegments('HK-01-IEPL', [])).toBe(true);
    expect(matchesSegments('HK-01-IEPL', ['hk', 'iepl'])).toBe(true);
    expect(matchesSegments('HK-01-IEPL', ['hk', 'us'])).toBe(false);
  });
});

describe('computeGroupDelayPatch', () => {
  it('marks omitted testable members as 0 and skips NO_LATENCY_TYPES', () => {
    const proxies: Record<string, ProxyNode> = {
      'HK-01': makeNode({ name: 'HK-01', type: 'Shadowsocks' }),
      'US-01': makeNode({ name: 'US-01', type: 'VMess' }),
      REJECT: makeNode({ name: 'REJECT', type: 'Reject' }),
      Auto: makeNode({ name: 'Auto', type: 'URLTest', now: 'JP-01', all: ['JP-01'] }),
      'JP-01': makeNode({ name: 'JP-01', type: 'Trojan' }),
    };

    const patch = computeGroupDelayPatch(
      ['HK-01', 'US-01', 'REJECT', 'Auto'],
      proxies,
      { 'HK-01': 115, 'JP-01': 80 }
    );

    expect(patch).toEqual({
      'HK-01': 115,
      'US-01': 0,
      Auto: 80,
    });
  });
});

describe('orderGroupNames', () => {
  it('orders groups according to GLOBAL.all and appends GLOBAL at the end', () => {
    const proxies: Record<string, ProxyNode> = {
      GLOBAL: makeNode({ name: 'GLOBAL', type: 'Selector', all: ['Proxy', 'DIRECT', 'Auto'] }),
      Auto: makeNode({ name: 'Auto', type: 'URLTest', all: ['HK-01'] }),
      Proxy: makeNode({ name: 'Proxy', type: 'Selector', all: ['Auto'] }),
      Extra: makeNode({ name: 'Extra', type: 'Fallback', all: ['HK-01'] }),
      DIRECT: makeNode({ name: 'DIRECT', type: 'Direct' }),
      'HK-01': makeNode({ name: 'HK-01', type: 'Shadowsocks' }),
    };

    expect(orderGroupNames(proxies)).toEqual(['Proxy', 'Auto', 'Extra', 'GLOBAL']);
  });
});

describe('resolveLeafNode', () => {
  it('follows nested group selections to the leaf and guards against cycles', () => {
    const proxies: Record<string, ProxyNode> = {
      Proxy: makeNode({ name: 'Proxy', type: 'Selector', now: 'Auto' }),
      Auto: makeNode({ name: 'Auto', type: 'URLTest', now: 'HK-01' }),
      'HK-01': makeNode({ name: 'HK-01', type: 'Shadowsocks' }),
      LoopA: makeNode({ name: 'LoopA', type: 'Selector', now: 'LoopB' }),
      LoopB: makeNode({ name: 'LoopB', type: 'Selector', now: 'LoopA' }),
    };

    expect(resolveLeafNode(proxies, 'Proxy')).toBe('HK-01');
    expect(resolveLeafNode(proxies, 'Missing')).toBe('Missing');
    // Cycle terminates without infinite loop
    expect(['LoopA', 'LoopB']).toContain(resolveLeafNode(proxies, 'LoopA'));
  });
});

describe('getNodeDelay', () => {
  it('prefers testedDelays over history and falls back to last history item', () => {
    const proxies: Record<string, ProxyNode> = {
      Proxy: makeNode({ name: 'Proxy', type: 'Selector', now: 'HK-01' }),
      'HK-01': makeNode({
        name: 'HK-01',
        type: 'Shadowsocks',
        history: [
          { time: '2026-01-01T00:00:00Z', delay: 200 },
          { time: '2026-01-01T00:01:00Z', delay: 120 },
        ],
      }),
      'US-01': makeNode({ name: 'US-01', type: 'VMess' }),
    };

    expect(getNodeDelay(proxies, {}, 'Proxy')).toBe(120);
    expect(getNodeDelay(proxies, { 'HK-01': 55 }, 'Proxy')).toBe(55);
    expect(getNodeDelay(proxies, {}, 'US-01')).toBe(-1);
  });
});

describe('buildGroupEntries', () => {
  it('folds [Drawer] groups when foldGroups is true and keeps flat when false', () => {
    const names = ['Proxy', 'Netflix [Media]', 'Spotify [Media]', 'GLOBAL'];

    const folded = buildGroupEntries(names, true);
    expect(folded).toEqual([
      { kind: 'group', key: 'Proxy', name: 'Proxy', label: 'Proxy' },
      {
        kind: 'drawer',
        key: 'drawer:Media',
        label: 'Media',
        members: [
          { name: 'Netflix [Media]', label: 'Netflix' },
          { name: 'Spotify [Media]', label: 'Spotify' },
        ],
      },
      { kind: 'group', key: 'GLOBAL', name: 'GLOBAL', label: 'GLOBAL' },
    ]);

    const flat = buildGroupEntries(names, false);
    expect(flat.every((e) => e.kind === 'group')).toBe(true);
    expect(flat).toHaveLength(4);
  });
});

describe('parseProviders', () => {
  it('filters out default and Compatible providers', () => {
    const raw: Record<string, ProxyProvider> = {
      default: { name: 'default', type: 'Proxy', vehicleType: 'Compatible', proxies: [] },
      compat: { name: 'compat', type: 'Proxy', vehicleType: 'Compatible', proxies: [] },
      sub1: { name: 'sub1', type: 'Proxy', vehicleType: 'HTTP', proxies: [] },
    };

    expect(parseProviders(raw).map((p) => p.name)).toEqual(['sub1']);
  });
});

describe('filterGroupEntries & resolveActiveTabSelection', () => {
  const proxies: Record<string, ProxyNode> = {
    Proxy: makeNode({ name: 'Proxy', type: 'Selector', all: ['HK-01', 'US-01'] }),
    'Netflix [Media]': makeNode({ name: 'Netflix [Media]', type: 'Selector', all: ['US-01'] }),
    'Spotify [Media]': makeNode({ name: 'Spotify [Media]', type: 'Selector', all: ['JP-01'] }),
    'HK-01': makeNode({ name: 'HK-01', type: 'Shadowsocks' }),
    'US-01': makeNode({ name: 'US-01', type: 'VMess' }),
    'JP-01': makeNode({ name: 'JP-01', type: 'Trojan' }),
  };

  const entries = buildGroupEntries(['Proxy', 'Netflix [Media]', 'Spotify [Media]'], true);

  it('filters groups and drawer members by search segments', () => {
    const filtered = filterGroupEntries(entries, proxies, ['jp-01'], (_group, raw, bySeg) =>
      bySeg ? raw.filter((n) => matchesSegments(n, ['jp-01'])) : raw
    );
    expect(filtered).toEqual([
      {
        kind: 'drawer',
        key: 'drawer:Media',
        label: 'Media',
        members: [{ name: 'Spotify [Media]', label: 'Spotify' }],
      },
    ]);
  });

  it('resolves active tab, drawer sub-selection, and providers tab fallback cleanly', () => {
    const first = resolveActiveTabSelection(entries, true, null, {});
    expect(first).toEqual({
      tabKey: 'Proxy',
      activeDrawer: null,
      activeGroupName: 'Proxy',
      isProvidersTab: false,
    });

    const drawerSelection = resolveActiveTabSelection(entries, true, 'drawer:Media', {
      'drawer:Media': 'Spotify [Media]',
    });
    expect(drawerSelection.tabKey).toBe('drawer:Media');
    expect(drawerSelection.activeDrawer?.members).toHaveLength(2);
    expect(drawerSelection.activeGroupName).toBe('Spotify [Media]');
    expect(drawerSelection.isProvidersTab).toBe(false);

    const providersSelection = resolveActiveTabSelection(entries, true, PROVIDERS_TAB_KEY, {});
    expect(providersSelection).toEqual({
      tabKey: PROVIDERS_TAB_KEY,
      activeDrawer: null,
      activeGroupName: null,
      isProvidersTab: true,
    });

    const emptyFallback = resolveActiveTabSelection([], true, 'Proxy', {});
    expect(emptyFallback.tabKey).toBe(PROVIDERS_TAB_KEY);
    expect(emptyFallback.isProvidersTab).toBe(true);
  });
});
