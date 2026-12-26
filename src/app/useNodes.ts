import { useAtomValue } from 'jotai';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { apiConfigAtom, attempt } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { orderProxyGroups } from '~/utils/format';
import { useCore, useRefresh } from './useCore';

export function useNodes() {
  const api = useAtomValue(apiConfigAtom);
  const { running, mode } = useCore();
  const [proxies, setProxies] = useState<Record<string, ProxyItem> | null>(null);
  const [dialers, setDialers] = useState<Record<string, DialerInfo>>({});
  const [testing, setTesting] = useState<string[]>([]);

  const load = useCallback(async () => {
    if (!running) return;
    await attempt(async () => {
      const [p, d] = await Promise.all([caliboxApi.getProxies(api), caliboxApi.getDialers(api).catch(() => ({ dialers: {} }))]);
      setProxies(p.proxies ?? {});
      setDialers(d.dialers ?? {});
    });
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const test = async (key: string, action: () => Promise<unknown>) => {
    setTesting((prev) => [...prev, key]);
    await attempt(action);
    await load();
    setTesting((prev) => prev.filter((k) => k !== key));
  };

  const testAll = async (names: string[]) => {
    const queue = [...names];
    const worker = async () => {
      for (let name = queue.shift(); name; name = queue.shift()) {
        const group = name;
        await test(group, () => caliboxApi.testGroupDelay(api, group));
      }
    };
    await Promise.all([worker(), worker(), worker()]);
  };

  return {
    proxies,
    dialers,
    testing,
    load,
    groups: useMemo(() => orderProxyGroups(proxies ?? {}, mode), [proxies, mode]),
    testGroup: (name: string) => test(name, () => caliboxApi.testGroupDelay(api, name)),
    testAll,
    testNode: (name: string) => test(name, () => caliboxApi.testProxyDelay(api, name)),
    unpin: (name: string) => test(name, () => caliboxApi.unpinGroup(api, name)),
    select: async (group: string, node: string) => {
      setProxies((prev) => prev && { ...prev, [group]: { ...prev[group], now: node } });
      await attempt(() => caliboxApi.selectProxy(api, group, node));
      await load();
      void tauriApi.syncTrayProxies().catch(() => {});
    },
  };
}

export type Nodes = ReturnType<typeof useNodes>;
