import { useAtom, useAtomValue } from 'jotai';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { MihomoApiError } from '~/api/mihomo';
import { tauriApi } from '~/api/tauri';
import { useI18n } from '~/i18n';
import { appSettingsAtom, coreStatusAtom, notify, useMihomoClient } from '~/store/app';
import {
  expandedProxyKeysAtom,
  hideUnavailableProxiesAtom,
  proxySearchAtom,
  proxySortAtom,
  searchCollapsedKeysAtom,
} from '~/store/proxies';
import type { ProxyNode, ProxyProvider } from '~/types/mihomo';
import { SelectionQueue } from './selectionQueue';
import {
  buildGroupEntries,
  computeGroupDelayPatch,
  getNodeDelay,
  indexLandingBases,
  isLeafProxy,
  matchesSegments,
  NO_LATENCY_TYPES,
  orderGroupNames,
  parseFilterSegments,
  parseProviders,
  resolveLeafNode,
  SELECTABLE_GROUP_TYPES,
} from './utils';

export function useProxiesData() {
  const client = useMihomoClient();
  const { t } = useI18n();
  const coreStatus = useAtomValue(coreStatusAtom);
  const settings = useAtomValue(appSettingsAtom);
  const [search, setSearch] = useAtom(proxySearchAtom);
  const [sortMode, setSortMode] = useAtom(proxySortAtom);
  const [hideDead, setHideDead] = useAtom(hideUnavailableProxiesAtom);
  const [expandedKeys, setExpandedKeys] = useAtom(expandedProxyKeysAtom);
  const [searchCollapsed, setSearchCollapsed] = useAtom(searchCollapsedKeysAtom);

  const [proxies, setProxies] = useState<Record<string, ProxyNode>>({});
  const [providers, setProviders] = useState<ProxyProvider[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [testedDelays, setTestedDelays] = useState<Record<string, number>>({});
  const [testingNodes, setTestingNodes] = useState<Record<string, boolean>>({});
  const [testingGroups, setTestingGroups] = useState<Record<string, boolean>>({});
  const [updatingProviders, setUpdatingProviders] = useState<Record<string, boolean>>({});
  const [healthcheckingProviders, setHealthcheckingProviders] = useState<Record<string, boolean>>({});

  const queuesRef = useRef<Map<string, SelectionQueue>>(new Map());
  const loadGenRef = useRef(0);
  const proxiesRef = useRef(proxies);
  const settingsRef = useRef(settings);
  const testingNodesRef = useRef<Set<string>>(new Set());
  const testingGroupsRef = useRef<Set<string>>(new Set());
  const healthcheckingProvidersRef = useRef<Set<string>>(new Set());
  const updatingAllProvidersRef = useRef(false);

  useEffect(() => {
    proxiesRef.current = proxies;
  }, [proxies]);

  useEffect(() => {
    settingsRef.current = settings;
  }, [settings]);

  const load = useCallback(async () => {
    const gen = ++loadGenRef.current;
    setLoading(true);
    try {
      const [proxiesRes, providersRes] = await Promise.all([
        client.getProxies(),
        client.getProxyProviders().catch(() => ({ providers: {} })),
      ]);
      if (gen !== loadGenRef.current) return;
      const nextProxies = proxiesRes.proxies ?? {};
      const nextProviders = parseProviders(providersRes.providers ?? {});
      for (const provider of nextProviders) {
        for (const p of provider.proxies) {
          if (!nextProxies[p.name]) {
            nextProxies[p.name] = p;
          }
        }
      }
      for (const [groupName, queue] of queuesRef.current.entries()) {
        if (queue.running() && nextProxies[groupName]) {
          nextProxies[groupName] = {
            ...nextProxies[groupName],
            now: queue.shown(),
          };
        }
      }
      proxiesRef.current = nextProxies;
      setProxies(nextProxies);
      setProviders(nextProviders);
      setLoadError(null);
    } catch (err) {
      if (gen !== loadGenRef.current) return;
      setLoadError(err instanceof Error ? err.message : String(err));
    } finally {
      if (gen === loadGenRef.current) {
        setLoading(false);
      }
    }
  }, [client]);

  useEffect(() => {
    if (coreStatus.state !== 'running') {
      loadGenRef.current++;
      void Promise.resolve().then(() => {
        setLoading(false);
        setLoadError(null);
      });
      return;
    }
    void Promise.resolve().then(() => load());
  }, [coreStatus.state, load]);

  // Clear temporary search-collapse overrides when search is cleared
  useEffect(() => {
    if (!search.trim()) {
      setSearchCollapsed({});
    }
  }, [search, setSearchCollapsed]);

  const segments = useMemo(() => parseFilterSegments(search), [search]);
  const filtering = segments.length > 0;

  const isExpanded = useCallback(
    (key: string) => {
      if (filtering) {
        return !searchCollapsed[key];
      }
      return Boolean(expandedKeys[key]);
    },
    [filtering, searchCollapsed, expandedKeys]
  );

  const toggleExpanded = useCallback(
    (key: string) => {
      if (filtering) {
        setSearchCollapsed((prev) => ({ ...prev, [key]: !prev[key] }));
      } else {
        setExpandedKeys((prev) => ({ ...prev, [key]: !prev[key] }));
      }
    },
    [filtering, setSearchCollapsed, setExpandedKeys]
  );

  const landingBases = useMemo(() => indexLandingBases(proxies), [proxies]);
  const groupNames = useMemo(() => orderGroupNames(proxies), [proxies]);
  const groupEntries = useMemo(
    () => buildGroupEntries(groupNames, settings.foldGroups),
    [groupNames, settings.foldGroups]
  );

  const filterAndSortMembers = useCallback(
    (groupName: string | null, rawMembers: string[], filterBySegments: boolean): string[] => {
      const owner = groupName ? proxies[groupName] : undefined;
      const out: string[] = [];
      for (const name of rawMembers) {
        if (filterBySegments && !matchesSegments(name, segments)) continue;
        const isLanding = landingBases.has(name);
        if (!settings.allowDirectLanding && !settings.foldRelays && isLanding) {
          continue;
        }
        if (
          hideDead &&
          isLeafProxy(proxies, name) &&
          getNodeDelay(proxies, testedDelays, name) === 0 &&
          owner?.now !== name &&
          (settings.allowDirectLanding || !isLanding)
        ) {
          continue;
        }
        out.push(name);
      }

      if (sortMode === 'name') {
        out.sort((a, b) => a.localeCompare(b, undefined, { sensitivity: 'base' }));
      } else if (sortMode === 'latency') {
        out.sort((a, b) => {
          const da = getNodeDelay(proxies, testedDelays, a);
          const db = getNodeDelay(proxies, testedDelays, b);
          return (da <= 0 ? Number.MAX_SAFE_INTEGER : da) - (db <= 0 ? Number.MAX_SAFE_INTEGER : db);
        });
      }
      return out;
    },
    [
      proxies,
      segments,
      landingBases,
      settings.allowDirectLanding,
      settings.foldRelays,
      hideDead,
      testedDelays,
      sortMode,
    ]
  );

  const closeStaleConnections = useCallback(
    async (groupName: string, leaf: string) => {
      try {
        const snap = await client.getConnections();
        const targets = (snap.connections ?? []).filter(
          (c) => c.chains.includes(groupName) && !c.chains.includes(leaf)
        );
        await Promise.allSettled(targets.map((c) => client.closeConnection(c.id)));
      } catch {
        // Ignore cleanup errors
      }
    },
    [client]
  );

  const selectNode = useCallback(
    (groupName: string, nodeName: string) => {
      const currentProxies = proxiesRef.current;
      const group = currentProxies[groupName];
      if (!group || !SELECTABLE_GROUP_TYPES.has(group.type) || group.now === nodeName) return;

      let queue = queuesRef.current.get(groupName);
      if (!queue || !queue.running()) {
        queue = new SelectionQueue(group.now ?? '');
        queuesRef.current.set(groupName, queue);
      }
      const toSend = queue.choose(nodeName);
      loadGenRef.current++;

      setProxies((prev) => {
        const current = prev[groupName];
        if (!current) return prev;
        const next = { ...prev, [groupName]: { ...current, now: nodeName } };
        proxiesRef.current = next;
        return next;
      });

      if (!toSend) return;

      const dispatch = async (targetNode: string) => {
        try {
          await client.selectProxy(groupName, targetNode);
          if (settingsRef.current.autoCloseConnections) {
            const leaf = resolveLeafNode(proxiesRef.current, targetNode);
            await closeStaleConnections(groupName, leaf);
          }
          const next = queue!.complete(targetNode, true);
          if (next) {
            await dispatch(next);
          } else {
            void load();
            void tauriApi.syncTrayProxies().catch(() => {});
          }
        } catch (err) {
          notify(
            `${groupName}: ${err instanceof Error ? err.message : String(err)}`,
            'error'
          );
          const next = queue!.complete(targetNode, false);
          setProxies((prev) => {
            const current = prev[groupName];
            if (!current) return prev;
            const nextMap = { ...prev, [groupName]: { ...current, now: queue!.shown() } };
            proxiesRef.current = nextMap;
            return nextMap;
          });
          if (next) {
            await dispatch(next);
          }
        }
      };

      void dispatch(toSend);
    },
    [client, closeStaleConnections, load]
  );

  const testNodeDelay = useCallback(
    async (nodeName: string) => {
      const currentProxies = proxiesRef.current;
      const target = resolveLeafNode(currentProxies, nodeName);
      const node = currentProxies[target];
      if (!node || NO_LATENCY_TYPES.has(node.type)) return;
      if (testingNodesRef.current.has(target)) return;
      testingNodesRef.current.add(target);
      setTestingNodes((prev) => ({ ...prev, [target]: true }));
      try {
        const currentSettings = settingsRef.current;
        const res = await client.testProxyDelay(
          target,
          currentSettings.testUrl || 'https://www.gstatic.com/generate_204',
          currentSettings.testTimeoutMs || 5000
        );
        setTestedDelays((prev) => ({ ...prev, [target]: res.delay }));
      } catch (err) {
        if (err instanceof MihomoApiError && (err.status === 408 || err.status === 504)) {
          setTestedDelays((prev) => ({ ...prev, [target]: 0 }));
        } else {
          notify(err instanceof Error ? err.message : String(err), 'error');
        }
      } finally {
        testingNodesRef.current.delete(target);
        setTestingNodes((prev) => ({ ...prev, [target]: false }));
      }
    },
    [client]
  );

  const testGroupDelay = useCallback(
    async (groupName: string) => {
      const currentProxies = proxiesRef.current;
      const group = currentProxies[groupName];
      if (!group?.all || testingGroupsRef.current.has(groupName)) return;
      testingGroupsRef.current.add(groupName);
      setTestingGroups((prev) => ({ ...prev, [groupName]: true }));
      const applyPatch = (patch: Record<string, number>) => {
        setTestedDelays((prev) => {
          const next = { ...prev, ...patch };
          for (const [member, delay] of Object.entries(patch)) {
            const leaf = resolveLeafNode(currentProxies, member);
            if (leaf !== member) {
              next[leaf] = delay;
            }
          }
          return next;
        });
      };
      try {
        const currentSettings = settingsRef.current;
        const result = await client.testGroupDelay(
          groupName,
          currentSettings.testUrl || 'https://www.gstatic.com/generate_204',
          currentSettings.testTimeoutMs || 5000
        );
        applyPatch(computeGroupDelayPatch(group.all ?? [], currentProxies, result));
      } catch (err) {
        if (err instanceof MihomoApiError && (err.status === 408 || err.status === 504)) {
          applyPatch(computeGroupDelayPatch(group.all ?? [], currentProxies, {}));
        } else {
          notify(err instanceof Error ? err.message : String(err), 'error');
        }
      } finally {
        testingGroupsRef.current.delete(groupName);
        setTestingGroups((prev) => ({ ...prev, [groupName]: false }));
      }
    },
    [client]
  );

  const updateProvider = useCallback(
    async (providerName: string) => {
      setUpdatingProviders((prev) => ({ ...prev, [providerName]: true }));
      try {
        await client.updateProxyProvider(providerName);
        notify(
          t('proxies.providerUpdated', 'Updated {{name}}', { name: providerName }),
          'success'
        );
        await load();
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err), 'error');
      } finally {
        setUpdatingProviders((prev) => ({ ...prev, [providerName]: false }));
      }
    },
    [client, load, t]
  );

  const healthcheckProvider = useCallback(
    async (providerName: string) => {
      if (healthcheckingProvidersRef.current.has(providerName)) return;
      healthcheckingProvidersRef.current.add(providerName);
      setHealthcheckingProviders((prev) => ({ ...prev, [providerName]: true }));
      try {
        await client.healthcheckProxyProvider(providerName);
        await load();
        notify(
          t('proxies.providerHealthchecked', 'Healthchecked {{name}}', { name: providerName }),
          'success'
        );
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err), 'error');
      } finally {
        healthcheckingProvidersRef.current.delete(providerName);
        setHealthcheckingProviders((prev) => ({ ...prev, [providerName]: false }));
      }
    },
    [client, load, t]
  );

  const updateAllProviders = useCallback(async () => {
    if (providers.length === 0 || updatingAllProvidersRef.current) return;
    updatingAllProvidersRef.current = true;
    const targetNames = providers.map((p) => p.name);
    setUpdatingProviders((prev) => {
      const next = { ...prev };
      for (const name of targetNames) {
        next[name] = true;
      }
      return next;
    });
    try {
      const results = await Promise.allSettled(
        targetNames.map((name) => client.updateProxyProvider(name))
      );
      await load();
      const succeeded = results.filter((r) => r.status === 'fulfilled').length;
      const failed = results.length - succeeded;
      if (failed > 0) {
        notify(
          t(
            'proxies.updateAllPartial',
            'Updated {{succeeded}} providers ({{failed}} failed)',
            { succeeded, failed }
          ),
          'error'
        );
      } else {
        notify(
          t('proxies.updateAllSuccess', 'Updated {{count}} providers', { count: succeeded }),
          'success'
        );
      }
    } finally {
      updatingAllProvidersRef.current = false;
      setUpdatingProviders((prev) => {
        const next = { ...prev };
        for (const name of targetNames) {
          next[name] = false;
        }
        return next;
      });
    }
  }, [client, load, providers, t]);

  return {
    proxies,
    providers,
    groupEntries,
    landingBases,
    loading,
    loadError,
    search,
    setSearch,
    segments,
    filtering,
    sortMode,
    setSortMode,
    hideDead,
    setHideDead,
    isExpanded,
    toggleExpanded,
    filterAndSortMembers,
    testedDelays,
    testingNodes,
    testingGroups,
    updatingProviders,
    healthcheckingProviders,
    load,
    selectNode,
    testNodeDelay,
    testGroupDelay,
    updateProvider,
    healthcheckProvider,
    updateAllProviders,
  };
}
