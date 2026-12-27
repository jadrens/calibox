import { describe, expect, it } from 'bun:test';
import type { ProxyItem } from '~/types/calibox';
import { groupEntries, listNodes, nameMatches, nowChain } from '~/utils/nodeList';

const node = (name: string, delay?: number): ProxyItem => ({ name, type: 'VLESS', history: delay === undefined ? [] : [{ time: '', delay }] });
const proxies: Record<string, ProxyItem> = Object.fromEntries(
  [node('hk1', 80), node('hk1{a}', 40), node('jp1', 0), node('us1', 60), node('eu1')].map((p) => [p.name, p]),
);
const filter = { query: '', sort: 'default', hideFailed: false, fold: true } as const;

describe('nodeList', () => {
  it('folds only when asked to', () => {
    const names = Object.keys(proxies);
    expect(listNodes(names, proxies, filter).map((f) => f.variants.length)).toEqual([2, 1, 1, 1]);
    expect(listNodes(names, proxies, { ...filter, fold: false }).map((f) => f.key)).toEqual(names);
  });

  it('hides failed nodes and sorts by delay', () => {
    const list = listNodes(Object.keys(proxies), proxies, { ...filter, hideFailed: true, sort: 'delay' });
    expect(list.map((f) => f.key)).toEqual(['hk1', 'us1', 'eu1']);
  });

  it('matches names and regions', () => {
    expect(nameMatches('land_vl_twmv1', '台湾')).toBe(true);
    expect(nameMatches('land_vl_twmv1', 'tw vl')).toBe(true);
    expect(nameMatches('land_vl_twmv1', '日本')).toBe(false);
  });

  it('collects tagged groups into drawers in order', () => {
    expect(groupEntries(['a', 'x[ai]', 'b', 'y[ai]'])).toEqual([
      { kind: 'group', name: 'a' },
      { kind: 'drawer', name: 'ai', members: ['x[ai]', 'y[ai]'] },
      { kind: 'group', name: 'b' },
    ]);
  });

  it('follows the current node and stops at loops', () => {
    const loop = { a: { name: 'a', type: 'Selector', now: 'b' }, b: { name: 'b', type: 'Selector', now: 'a' } };
    expect(nowChain(loop, 'a')).toEqual(['b', 'a']);
  });

  it('sorts node lists by positive delay ascending while preserving order for failed/untested', () => {
    const list = listNodes(Object.keys(proxies), proxies, { ...filter, hideFailed: false, sort: 'delay' });
    expect(list.map((f) => f.key)).toEqual(['hk1', 'us1', 'jp1', 'eu1']);
  });
});
