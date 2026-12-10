import type { ProxyNode, ProxyProvider } from '~/types/mihomo';
import { parseDrawerName, parseRelayName } from './relayNames';

export const BUILTIN_TYPES = new Set([
  'Direct',
  'Reject',
  'RejectDrop',
  'Pass',
  'Compatible',
  'Selector',
  'URLTest',
  'Fallback',
  'LoadBalance',
  'Relay',
  'Unknown',
]);

export const SELECTABLE_GROUP_TYPES = new Set(['Selector', 'URLTest', 'Fallback']);
export const AUTO_BADGE_GROUP_TYPES = new Set(['URLTest', 'Fallback', 'LoadBalance', 'Relay']);
export const NO_LATENCY_TYPES = new Set(['Reject', 'RejectDrop', 'Pass']);
export const PROVIDERS_TAB_KEY = '__providers__';

export function parseFilterSegments(filter: string): string[] {
  return filter
    .toLowerCase()
    .split(' ')
    .map((s) => s.trim())
    .filter(Boolean);
}

export function matchesSegments(name: string, segments: string[]): boolean {
  if (segments.length === 0) return true;
  const lower = name.toLowerCase();
  return segments.every((seg) => lower.includes(seg));
}

export function computeGroupDelayPatch(
  members: string[],
  proxies: Record<string, ProxyNode>,
  result: Record<string, number>
): Record<string, number> {
  const patch: Record<string, number> = {};
  for (const member of members) {
    const leaf = resolveLeafNode(proxies, member);
    const leafNode = proxies[leaf];
    if (leafNode && NO_LATENCY_TYPES.has(leafNode.type)) {
      continue;
    }
    patch[member] =
      member in result
        ? result[member]
        : leaf !== member && leaf in result
          ? result[leaf]
          : 0;
  }
  return patch;
}

export function orderGroupNames(proxies: Record<string, ProxyNode>): string[] {
  const globalGroup = proxies.GLOBAL;
  const globalAll = globalGroup?.all ?? [];
  const ordered: string[] = [];
  const seen = new Set<string>();

  for (const name of globalAll) {
    const node = proxies[name];
    if (node?.all && !seen.has(name)) {
      ordered.push(name);
      seen.add(name);
    }
  }

  for (const [name, node] of Object.entries(proxies)) {
    if (name !== 'GLOBAL' && node.all && !seen.has(name)) {
      ordered.push(name);
      seen.add(name);
    }
  }

  if (globalGroup?.all) {
    ordered.push('GLOBAL');
  }
  return ordered;
}

export function indexLandingBases(proxies: Record<string, ProxyNode>): Set<string> {
  const bases = new Set<string>();
  for (const name of Object.keys(proxies)) {
    const parsed = parseRelayName(name);
    if (parsed) bases.add(parsed.base);
  }
  return bases;
}

export function resolveLeafNode(proxies: Record<string, ProxyNode>, name: string): string {
  let current = name;
  for (let i = 0; i < 8; i++) {
    const node = proxies[current];
    if (!node?.now) break;
    current = node.now;
  }
  return current;
}

export function lastHistoryDelay(node: ProxyNode | undefined): number {
  if (!node?.history || node.history.length === 0) return -1;
  return node.history[node.history.length - 1]?.delay ?? -1;
}

export function getNodeDelay(
  proxies: Record<string, ProxyNode>,
  testedDelays: Record<string, number>,
  name: string
): number {
  const leaf = resolveLeafNode(proxies, name);
  if (leaf in testedDelays) return testedDelays[leaf];
  return lastHistoryDelay(proxies[leaf]);
}

export function isLeafProxy(proxies: Record<string, ProxyNode>, name: string): boolean {
  const node = proxies[name];
  return Boolean(node && !node.all && !BUILTIN_TYPES.has(node.type));
}

export interface GroupDrawerItem {
  kind: 'drawer';
  key: string;
  label: string;
  members: Array<{ name: string; label: string }>;
}

export interface SingleGroupItem {
  kind: 'group';
  key: string;
  name: string;
  label: string;
}

export type TopGroupEntry = GroupDrawerItem | SingleGroupItem;

export function buildGroupEntries(groupNames: string[], foldGroups: boolean): TopGroupEntry[] {
  const entries: TopGroupEntry[] = [];
  const drawers = new Map<string, GroupDrawerItem>();

  for (const name of groupNames) {
    const parsed = foldGroups ? parseDrawerName(name) : null;
    if (parsed) {
      let drawer = drawers.get(parsed.drawer);
      if (!drawer) {
        drawer = {
          kind: 'drawer',
          key: `drawer:${parsed.drawer}`,
          label: parsed.drawer,
          members: [],
        };
        drawers.set(parsed.drawer, drawer);
        entries.push(drawer);
      }
      drawer.members.push({ name, label: parsed.label });
    } else {
      entries.push({
        kind: 'group',
        key: name,
        name,
        label: name,
      });
    }
  }
  return entries;
}

export function filterGroupEntries(
  entries: TopGroupEntry[],
  proxies: Record<string, ProxyNode>,
  segments: string[],
  filterMembers: (groupName: string, rawMembers: string[], filterBySegments: boolean) => string[]
): TopGroupEntry[] {
  const filtering = segments.length > 0;
  const result: TopGroupEntry[] = [];

  for (const entry of entries) {
    if (entry.kind === 'group') {
      const group = proxies[entry.name];
      if (!group?.all) continue;
      if (filtering) {
        const nameMatched = matchesSegments(entry.name, segments);
        const members = filterMembers(entry.name, group.all, !nameMatched);
        if (!nameMatched && members.length === 0) continue;
      }
      result.push(entry);
    } else {
      const visibleMembers = entry.members.filter((m) => {
        const group = proxies[m.name];
        if (!group?.all) return false;
        if (!filtering) return true;
        const nameMatched = matchesSegments(m.name, segments);
        if (nameMatched) return true;
        return filterMembers(m.name, group.all, true).length > 0;
      });
      if (visibleMembers.length === 0) continue;
      result.push({ ...entry, members: visibleMembers });
    }
  }

  return result;
}

export interface ActiveTabSelection {
  tabKey: string | null;
  activeDrawer: GroupDrawerItem | null;
  activeGroupName: string | null;
  isProvidersTab: boolean;
}

export function resolveActiveTabSelection(
  visibleEntries: TopGroupEntry[],
  hasVisibleProviders: boolean,
  activeTabKey: string | null,
  drawerGroupMap: Record<string, string>
): ActiveTabSelection {
  if (activeTabKey === PROVIDERS_TAB_KEY && hasVisibleProviders) {
    return {
      tabKey: PROVIDERS_TAB_KEY,
      activeDrawer: null,
      activeGroupName: null,
      isProvidersTab: true,
    };
  }

  const matched = visibleEntries.find((e) => e.key === activeTabKey) ?? visibleEntries[0];
  if (!matched) {
    if (hasVisibleProviders) {
      return {
        tabKey: PROVIDERS_TAB_KEY,
        activeDrawer: null,
        activeGroupName: null,
        isProvidersTab: true,
      };
    }
    return {
      tabKey: null,
      activeDrawer: null,
      activeGroupName: null,
      isProvidersTab: false,
    };
  }

  if (matched.kind === 'group') {
    return {
      tabKey: matched.key,
      activeDrawer: null,
      activeGroupName: matched.name,
      isProvidersTab: false,
    };
  }

  const savedMember = drawerGroupMap[matched.key];
  const member =
    matched.members.find((m) => m.name === savedMember) ?? matched.members[0] ?? null;

  return {
    tabKey: matched.key,
    activeDrawer: matched,
    activeGroupName: member ? member.name : null,
    isProvidersTab: false,
  };
}

export function parseProviders(raw: Record<string, ProxyProvider>): ProxyProvider[] {
  return Object.values(raw).filter(
    (p) => p.name !== 'default' && p.vehicleType !== 'Compatible'
  );
}
