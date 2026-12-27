import { useAtomValue } from 'jotai';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
  const [testing, setTesting] = useState<ReadonlySet<string>>(() => new Set());
  const inflight = useRef<Promise<void> | null>(null);
  const queued = useRef(false);

  const load = useCallback(async () => {
    if (!running) {
      setProxies(null);
      setDialers({});
      setTesting(new Set());
      return;
    }
    await attempt(async () => {
      const [p, d] = await Promise.all([caliboxApi.getProxies(api), caliboxApi.getDialers(api).catch(() => ({ dialers: {} }))]);
      setProxies(p.proxies ?? {});
      setDialers(d.dialers ?? {});
    });
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const refreshProxies = useCallback(async () => {
    if (!running) return;
    if (inflight.current) {
      queued.current = true;
      return inflight.current;
    }
    const run = (async () => {
      do {
        queued.current = false;
        await attempt(async () => {
          const p = await caliboxApi.getProxies(api);
          setProxies(p.proxies ?? {});
        });
      } while (queued.current);
    })().finally(() => {
      inflight.current = null;
    });
    inflight.current = run;
    return run;
  }, [api, running]);

  const setBusy = useCallback((key: string, active: boolean) => {
    setTesting((prev) => {
      if (active === prev.has(key)) return prev;
      const next = new Set(prev);
      if (active) next.add(key);
      else next.delete(key);
      return next;
    });
  }, []);

  const test = useCallback(
    async (key: string, action: () => Promise<unknown>) => {
      setBusy(key, true);
      try {
        await attempt(action);
        await refreshProxies();
      } finally {
        setBusy(key, false);
      }
    },
    [refreshProxies, setBusy],
  );

  const testGroup = useCallback((name: string) => test(name, () => caliboxApi.testGroupDelay(api, name)), [api, test]);
  const testNode = useCallback((name: string) => test(name, () => caliboxApi.testProxyDelay(api, name)), [api, test]);
  const unpin = useCallback((name: string) => test(name, () => caliboxApi.unpinGroup(api, name)), [api, test]);

  const testAll = useCallback(
    async (names: string[]) => {
      const queue = [...names];
      const worker = async () => {
        for (let name = queue.shift(); name; name = queue.shift()) {
          const group = name;
          await test(group, () => caliboxApi.testGroupDelay(api, group));
        }
      };
      await Promise.all([worker(), worker(), worker()]);
    },
    [api, test],
  );

  const select = useCallback(
    async (group: string, node: string) => {
      setProxies((prev) => prev && { ...prev, [group]: { ...prev[group], now: node } });
      await attempt(() => caliboxApi.selectProxy(api, group, node));
      await refreshProxies();
      void tauriApi.syncTrayProxies().catch(() => {});
    },
    [api, refreshProxies],
  );

  const groups = useMemo(() => orderProxyGroups(proxies ?? {}, mode), [proxies, mode]);

  return useMemo(
    () => ({
      proxies,
      dialers,
      testing,
      load,
      groups,
      testGroup,
      testAll,
      testNode,
      unpin,
      select,
    }),
    [proxies, dialers, testing, load, groups, testGroup, testAll, testNode, unpin, select],
  );
}

export type Nodes = ReturnType<typeof useNodes>;
