import { describe, expect, it } from 'bun:test';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { firstHop, foldRelayNodes, parseGroupName, splitRelayName } from '~/utils/relayNames';

describe('relayNames', () => {
  it('splits trailing {tag} strictly', () => {
    expect(splitRelayName('hk-node{vless}')).toEqual({ base: 'hk-node', tag: 'vless' });
    expect(splitRelayName('hk-node-plain')).toEqual({ base: 'hk-node-plain', tag: null });
    expect(splitRelayName('hk-node{}')).toEqual({ base: 'hk-node{}', tag: null });
    expect(splitRelayName('{onlytag}')).toEqual({ base: '{onlytag}', tag: null });
  });

  it('parses [tag] group drawers strictly', () => {
    expect(parseGroupName('Proxy[main]')).toEqual({ displayName: 'Proxy', drawer: 'main' });
    expect(parseGroupName('Proxy')).toEqual({ displayName: 'Proxy', drawer: null });
  });

  it('folds nodes with identical base and trailing {tag}', () => {
    const folded = foldRelayNodes(['jp-1{hy2}', 'jp-1{vless}', 'us-1']);
    expect(folded.length).toBe(2);
    expect(folded[0].base).toBe('jp-1');
    expect(folded[0].variants.length).toBe(2);
    expect(folded[1].base).toBe('us-1');
  });

  it('finds the protocol of a relay', () => {
    const proxies: Record<string, ProxyItem> = {
      DIRECT: { name: 'DIRECT', type: 'Direct' },
      hk: { name: 'hk', type: 'Vless' },
      'us{hk}': { name: 'us{hk}', type: 'Tsubasa', transport: 'udp-quic' },
    };
    const via = (now: string): Record<string, DialerInfo> => ({
      'us{hk}': { name: 'us{hk}', default: now, override: null, selected: now, now, groups: [] },
    });
    // A relay that is a node of its own, without a front hop.
    expect(firstHop(proxies, {}, 'us{hk}')?.type).toBe('Tsubasa');
    expect(firstHop(proxies, via('DIRECT'), 'us{hk}')?.type).toBe('Tsubasa');
    expect(firstHop(proxies, via('hk'), 'us{hk}')?.type).toBe('Vless');
    expect(firstHop(proxies, {}, 'gone')).toBeUndefined();
  });
});
