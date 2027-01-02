import { useAtomValue } from 'jotai';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { apiConfigAtom, appSettingsAtom, attempt, notify } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import type { NodeHealthSummary } from '~/types/ipc';
import { orderProxyGroups } from '~/utils/format';
import {
  applyGroupDelays,
  applyProxyDelay,
  createRefreshCoalescer,
  reconcileDialers,
  reconcileProxies,
} from '~/utils/nodesState';
import { useCore, useRefresh } from './useCore';

const REFRESH_COALESCE_MS = 350;

export function useNodes() {
  const api = useAtomValue(apiConfigAtom);
  const testUrl = useAtomValue(appSettingsAtom).delayTestUrl;
  const { running, mode } = useCore();
  const [proxies, setProxies] = useState<Record<string, ProxyItem> | null>(null);
  const [dialers, setDialers] = useState<Record<string, DialerInfo>>({});
  const [health, setHealth] = useState<Record<string, NodeHealthSummary>>({});
  const [networkFingerprint, setNetworkFingerprint] = useState('');
  const [testing, setTesting] = useState<ReadonlySet<string>>(() => new Set());
  /** Why there is nothing to show yet. */
  const [error, setError] = useState<string | null>(null);
  /** How many of the groups are tested, while all are. */
  const [progress, setProgress] = useState<{ done: number; total: number } | null>(null);
  const shown = useRef(false);
  shown.current = proxies !== null;
  const inflight = useRef<Promise<void> | null>(null);
  const queued = useRef(false);

  const syncHealth = useCallback(async () => {
    try {
      const snap = await tauriApi.getNodeHealth();
      setHealth(snap.nodes ?? {});
      setNetworkFingerprint(snap.fingerprint ?? '');
    } catch {
      // ignore in non-tauri test environments
    }
  }, []);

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
          setProxies((prev) => reconcileProxies(prev, p.proxies ?? {}));
        });
        void syncHealth();
      } while (queued.current);
    })().finally(() => {
      inflight.current = null;
    });
    inflight.current = run;
    return run;
  }, [api, running, syncHealth]);

  const refreshRef = useRef(refreshProxies);
  refreshRef.current = refreshProxies;

  const coalescer = useMemo(
    () =>
      createRefreshCoalescer(
        REFRESH_COALESCE_MS,
        () => refreshRef.current(),
        (fn, ms) => window.setTimeout(fn, ms),
        (id) => window.clearTimeout(id),
      ),
    [],
  );

  useEffect(() => () => coalescer.cancel(), [coalescer]);

  const load = useCallback(async () => {
    if (!running) {
      coalescer.cancel();
      setProxies((prev) => (prev === null ? prev : null));
      setError(null);
      setDialers((prev) => (Object.keys(prev).length === 0 ? prev : {}));
      setTesting((prev) => (prev.size === 0 ? prev : new Set()));
      return;
    }
    try {
      const [p, d] = await Promise.all([caliboxApi.getProxies(api), caliboxApi.getDialers(api).catch(() => ({ dialers: {} }))]);
      setProxies((prev) => reconcileProxies(prev, p.proxies ?? {}));
      setDialers((prev) => reconcileDialers(prev, d.dialers ?? {}));
      setError(null);
    } catch (err) {
      const text = err instanceof Error ? err.message : String(err);
      if (shown.current) notify(text, 'error');
      else setError(text);
    }
    void syncHealth();
  }, [api, coalescer, running, syncHealth]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const setBusy = useCallback((key: string, active: boolean) => {
    setTesting((prev) => {
      if (active === prev.has(key)) return prev;
      const next = new Set(prev);
      if (active) next.add(key);
      else next.delete(key);
      return next;
    });
  }, []);

  const testGroup = useCallback(
    async (name: string) => {
      setBusy(name, true);
      try {
        const delays = await attempt(() => caliboxApi.testGroupDelay(api, name, testUrl));
        if (delays) {
          const testedAt = new Date().toISOString();
          setProxies((prev) => applyGroupDelays(prev, delays, testedAt));
          void tauriApi
            .recordNodeProbes(delays)
            .then((snap) => {
              setHealth(snap.nodes ?? {});
              setNetworkFingerprint(snap.fingerprint ?? '');
            })
            .catch(() => {});
        }
        coalescer.request();
      } finally {
        setBusy(name, false);
      }
    },
    [api, coalescer, setBusy, testUrl],
  );

  const testNode = useCallback(
    async (name: string) => {
      setBusy(name, true);
      try {
        const res = await attempt(() => caliboxApi.testProxyDelay(api, name, testUrl));
        if (res !== undefined) {
          const delay = typeof res?.delay === 'number' ? res.delay : 0;
          const testedAt = new Date().toISOString();
          setProxies((prev) => applyProxyDelay(prev, name, delay, testedAt));
          void tauriApi
            .recordNodeProbes({ [name]: delay })
            .then((snap) => {
              setHealth(snap.nodes ?? {});
              setNetworkFingerprint(snap.fingerprint ?? '');
            })
            .catch(() => {});
        }
        coalescer.request();
      } finally {
        setBusy(name, false);
      }
    },
    [api, coalescer, setBusy, testUrl],
  );

  const unpin = useCallback(
    async (name: string) => {
      setBusy(name, true);
      try {
        await attempt(() => caliboxApi.unpinGroup(api, name));
        await refreshProxies();
      } finally {
        setBusy(name, false);
      }
    },
    [api, refreshProxies, setBusy],
  );

  const testAll = useCallback(
    async (names: string[]) => {
      coalescer.hold();
      const queue = [...names];
      setProgress({ done: 0, total: names.length });
      const worker = async () => {
        for (let name = queue.shift(); name; name = queue.shift()) {
          await testGroup(name);
          setProgress((prev) => prev && { ...prev, done: prev.done + 1 });
        }
      };
      try {
        await Promise.all([worker(), worker(), worker()]);
      } finally {
        setProgress(null);
        await coalescer.release();
      }
    },
    [coalescer, testGroup],
  );

  const select = useCallback(
    async (group: string, node: string) => {
      setProxies((prev) =>
        !prev || !prev[group] || prev[group].now === node
          ? prev
          : { ...prev, [group]: { ...prev[group], now: node } },
      );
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
      health,
      networkFingerprint,
      testing,
      error,
      progress,
      load,
      groups,
      testGroup,
      testAll,
      testNode,
      unpin,
      select,
    }),
    [proxies, dialers, health, networkFingerprint, testing, error, progress, load, groups, testGroup, testAll, testNode, unpin, select],
  );
}

export type Nodes = ReturnType<typeof useNodes>;
