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

function parseQueryWords(query: string): string[] {
  const trimmed = query.trim().toLowerCase();
  return trimmed ? trimmed.split(/\s+/) : [];
}

function matchesWords(name: string, words: string[]): boolean {
  if (words.length === 0) return true;
  const text = `${name}\n${regionLabel(name)}`.toLowerCase();
  for (let i = 0; i < words.length; i++) {
    if (!text.includes(words[i])) return false;
  }
  return true;
}

export function nameMatches(name: string, query: string): boolean {
  return matchesWords(name, parseQueryWords(query));
}

export function listNodes(names: string[], proxies: Proxies, { query, region, sort, hideFailed, fold }: NodeFilter): FoldedNodeGroup[] {
  const words = parseQueryWords(query);
  const shown = names.filter(
    (n) => (words.length === 0 || matchesWords(n, words)) && (!region || regionOf(n) === region) && !(hideFailed && resolveDelay(proxies, n) === 0),
  );
  const list = fold ? foldRelayNodes(shown) : shown.map((n) => ({ key: n, base: n, primary: n, variants: [{ name: n, tag: null }] }));
  if (sort === 'name') list.sort((a, b) => a.base.localeCompare(b.base));
  if (sort === 'delay') {
    const ranked = list.map((f) => {
      let best = Number.MAX_SAFE_INTEGER;
      for (const v of f.variants) {
        const d = resolveDelay(proxies, v.name) || Number.MAX_SAFE_INTEGER;
        if (d < best) best = d;
      }
      return [f, best] as const;
    });
    ranked.sort((a, b) => a[1] - b[1]);
    return ranked.map(([f]) => f);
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
