import type { ProxyItem } from '~/types/calibox';
import { resolveDelay } from './format';
import { regionLabel, regionOf } from './regions';
import { type FoldedNodeGroup, foldRelayNodes, parseGroupName } from './relayNames';

export type NodeSort = 'default' | 'delay' | 'name';

export interface NodeFilter {
  query: string;
  region?: string;
  sort: NodeSort;
  hideFailed: boolean;
  fold: boolean;
}

type Proxies = Record<string, ProxyItem>;

export function nameMatches(name: string, query: string): boolean {
  const text = `${name}\n${regionLabel(name)}`.toLowerCase();
  return query
    .toLowerCase()
    .split(/\s+/)
    .every((word) => text.includes(word));
}

export function listNodes(names: string[], proxies: Proxies, { query, region, sort, hideFailed, fold }: NodeFilter): FoldedNodeGroup[] {
  const shown = names.filter(
    (n) => (!query || nameMatches(n, query)) && (!region || regionOf(n) === region) && !(hideFailed && resolveDelay(proxies, n) === 0),
  );
  const list = fold ? foldRelayNodes(shown) : shown.map((n) => ({ key: n, base: n, primary: n, variants: [{ name: n, tag: null }] }));
  if (sort === 'name') list.sort((a, b) => a.base.localeCompare(b.base));
  if (sort === 'delay') {
    const rank = (f: FoldedNodeGroup) => Math.min(...f.variants.map((v) => resolveDelay(proxies, v.name) || Number.MAX_SAFE_INTEGER));
    list.sort((a, b) => rank(a) - rank(b));
  }
  return list;
}

export function nowChain(proxies: Proxies, name: string): string[] {
  const chain: string[] = [];
  let next = proxies[name]?.now;
  while (next && chain.length < 4 && !chain.includes(next)) {
    chain.push(next);
    next = proxies[next]?.now;
  }
  return chain;
}

export type GroupEntry = { kind: 'group'; name: string } | { kind: 'drawer'; name: string; members: string[] };

export function groupEntries(names: string[]): GroupEntry[] {
  const entries: GroupEntry[] = [];
  const drawers = new Map<string, string[]>();
  for (const name of names) {
    const { drawer } = parseGroupName(name);
    if (!drawer) {
      entries.push({ kind: 'group', name });
      continue;
    }
    const members = drawers.get(drawer);
    if (members) {
      members.push(name);
      continue;
    }
    const first = [name];
    drawers.set(drawer, first);
    entries.push({ kind: 'drawer', name: drawer, members: first });
  }
  return entries;
}
