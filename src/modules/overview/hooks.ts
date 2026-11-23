import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import { useCallback, useEffect, useRef, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { useI18n } from '~/i18n';
import { orderGroupNames, resolveLeafNode } from '~/modules/proxies/utils';
import {
  controllerConfigAtom,
  coreStatusAtom,
  notify,
  systemProxyStatusAtom,
  tunStatusAtom,
  useMihomoClient,
} from '~/store/app';
import type { ProfileMeta } from '~/types/ipc';
import type { MihomoConfig, OutboundMode, TrafficPoint } from '~/types/mihomo';

const MAX_SAMPLES = 40;

export interface TrafficSample extends TrafficPoint {
  ts: number;
}

export interface PrimaryOutboundSummary {
  groupName: string;
  selected: string;
  leaf: string;
  leafType: string;
}

export interface GroupQuickSummary {
  name: string;
  now: string;
}

export function useOverviewData() {
  const { t } = useI18n();
  const client = useMihomoClient();
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const controller = useAtomValue(controllerConfigAtom);
  const [systemProxy, setSystemProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const setCoreAtom = useSetAtom(coreStatusAtom);

  const [samples, setSamples] = useState<TrafficSample[]>([]);
  const [memorySamples, setMemorySamples] = useState<number[]>([]);
  const [totalDown, setTotalDown] = useState<number>(0);
  const [totalUp, setTotalUp] = useState<number>(0);
  const [connectionsCount, setConnectionsCount] = useState<number>(0);
  const [memoryInUse, setMemoryInUse] = useState<number>(0);
  const [coreConfig, setCoreConfig] = useState<MihomoConfig | null>(null);
  const [coreVersion, setCoreVersion] = useState<string | null>(null);
  const [controllerError, setControllerError] = useState<string | null>(null);
  const [busyAction, setBusyAction] = useState<string | null>(null);
  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [primaryOutbound, setPrimaryOutbound] = useState<PrimaryOutboundSummary | null>(null);
  const [topGroups, setTopGroups] = useState<GroupQuickSummary[]>([]);

  const pollGenRef = useRef(0);
  const proxyPollGenRef = useRef(0);

  const refreshProfiles = useCallback(async () => {
    try {
      const list = await tauriApi.listProfiles();
      setProfiles(list);
    } catch {
      // Ignore profile list errors during startup
    }
  }, []);

  const refreshCoreAndSystem = useCallback(async () => {
    try {
      const [status, sysProxy, tun] = await Promise.all([
        tauriApi.getCoreStatus(),
        tauriApi.getSystemProxyStatus(),
        tauriApi.getTunStatus(),
      ]);
      setCoreStatus(status);
      setSystemProxy(sysProxy);
      setTunStatus(tun);
    } catch {
      // Backend might be initializing during startup
    }
    void refreshProfiles();
  }, [setCoreStatus, setSystemProxy, setTunStatus, refreshProfiles]);

  const refreshProxySummary = useCallback(
    async (modeHint?: string) => {
      const gen = ++proxyPollGenRef.current;
      try {
        const res = await client.getProxies();
        if (gen !== proxyPollGenRef.current) return;
        const map = res.proxies ?? {};
        const ordered = orderGroupNames(map);
        const nonGlobal = ordered.filter((name) => name !== 'GLOBAL');
        const modeLower = (modeHint ?? '').toLowerCase();
        const primaryGroupName =
          modeLower === 'global' && map.GLOBAL
            ? 'GLOBAL'
            : (nonGlobal[0] ?? ordered[0] ?? null);

        if (primaryGroupName && map[primaryGroupName]) {
          const groupNode = map[primaryGroupName];
          const selected = groupNode.now ?? primaryGroupName;
          const leaf = resolveLeafNode(map, selected);
          const leafType = map[leaf]?.type ?? groupNode.type ?? 'Proxy';
          setPrimaryOutbound({
            groupName: primaryGroupName,
            selected,
            leaf,
            leafType,
          });
        } else {
          setPrimaryOutbound(null);
        }

        const groupsList = (nonGlobal.length > 0 ? nonGlobal : ordered)
          .slice(0, 4)
          .map((name) => ({
            name,
            now: map[name]?.now ?? '—',
          }));
        setTopGroups(groupsList);
      } catch {
        // Ignore transient disconnect
      }
    },
    [client]
  );

  const refreshController = useCallback(async () => {
    try {
      const [cfg, ver] = await Promise.all([client.getConfigs(), client.getVersion()]);
      setCoreConfig(cfg);
      setCoreVersion(ver.version);
      setControllerError(null);
      void refreshProxySummary(cfg.mode);
    } catch (err) {
      setCoreConfig(null);
      setControllerError(err instanceof Error ? err.message : String(err));
    }
  }, [client, refreshProxySummary]);

  useEffect(() => {
    void Promise.resolve().then(() => {
      void refreshCoreAndSystem();
    });
  }, [refreshCoreAndSystem]);

  useEffect(() => {
    let active = true;
    let unlisten: (() => void) | undefined;
    void tauriApi
      .onProfilesUpdated(() => {
        if (active) void refreshProfiles();
      })
      .then((fn) => {
        if (active) unlisten = fn;
        else fn();
      })
      .catch(() => {});
    return () => {
      active = false;
      unlisten?.();
    };
  }, [refreshProfiles]);

  useEffect(() => {
    if (coreStatus.state !== 'running') {
      proxyPollGenRef.current++;
      void Promise.resolve().then(() => {
        setSamples([]);
        setMemorySamples([]);
        setCoreConfig(null);
        setCoreVersion(null);
        setControllerError(null);
        setMemoryInUse(0);
        setConnectionsCount(0);
        setTotalDown(0);
        setTotalUp(0);
        setPrimaryOutbound(null);
        setTopGroups([]);
      });
      return;
    }
    void Promise.resolve().then(() => {
      void refreshController();
    });
  }, [coreStatus.state, refreshController]);

  // WebSocket streams for /traffic and /memory
  useEffect(() => {
    if (coreStatus.state !== 'running') return;
    let active = true;
    const closeTraffic = client.subscribeTraffic((point) => {
      if (!active) return;
      setSamples((prev) => {
        const next = [...prev, { ...point, ts: Date.now() }];
        return next.length > MAX_SAMPLES ? next.slice(next.length - MAX_SAMPLES) : next;
      });
    });

    const closeMemory = client.subscribeMemory((point) => {
      if (!active) return;
      if (point.inuse > 0) {
        setMemoryInUse(point.inuse);
        setMemorySamples((prev) => {
          const next = [...prev, point.inuse];
          return next.length > MAX_SAMPLES ? next.slice(next.length - MAX_SAMPLES) : next;
        });
      }
    });

    return () => {
      active = false;
      closeTraffic();
      closeMemory();
    };
  }, [client, coreStatus.state]);

  // Poll /connections every 2s for active count & session totals
  useEffect(() => {
    if (coreStatus.state !== 'running') {
      pollGenRef.current++;
      return;
    }
    let active = true;
    const poll = async () => {
      const gen = ++pollGenRef.current;
      try {
        const snap = await client.getConnections();
        if (!active || gen !== pollGenRef.current) return;
        setConnectionsCount(snap.connections?.length ?? 0);
        setTotalDown(snap.downloadTotal ?? 0);
        setTotalUp(snap.uploadTotal ?? 0);
      } catch {
        // Ignore transient disconnect
      }
    };
    void poll();
    const timer = window.setInterval(() => {
      void poll();
    }, 2000);
    return () => {
      active = false;
      window.clearInterval(timer);
    };
  }, [client, coreStatus.state]);

  // Poll /proxies every 5s while core is running to keep primary outbound fresh
  useEffect(() => {
    if (coreStatus.state !== 'running') return;
    const modeHint = coreConfig?.mode;
    const timer = window.setInterval(() => {
      void refreshProxySummary(modeHint);
    }, 5000);
    return () => window.clearInterval(timer);
  }, [coreStatus.state, coreConfig?.mode, refreshProxySummary]);

  const startCore = async () => {
    setBusyAction('core');
    try {
      const next = await tauriApi.startCore();
      setCoreAtom(next);
      await refreshController();
      notify(t('overview.coreStarted', 'Core started'), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const stopCore = async () => {
    setBusyAction('core');
    try {
      const next = await tauriApi.stopCore();
      setCoreAtom(next);
      setSamples([]);
      setMemorySamples([]);
      setCoreConfig(null);
      notify(t('overview.coreStopped', 'Core stopped'), 'info');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const restartCore = async () => {
    setBusyAction('core');
    try {
      const next = await tauriApi.restartCore();
      setCoreAtom(next);
      await refreshController();
      notify(t('overview.coreRestarted', 'Core restarted'), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const toggleSystemProxy = async (enabled: boolean) => {
    setBusyAction('sysproxy');
    try {
      const next = await tauriApi.setSystemProxy(enabled);
      setSystemProxy(next);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const toggleTun = async (enabled: boolean) => {
    setBusyAction('tun');
    try {
      const next = await tauriApi.setTunEnabled(enabled);
      setTunStatus(next);
      await refreshController();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const setupTunPrivilege = async () => {
    setBusyAction('tun-priv');
    try {
      const next = await tauriApi.prepareTunPrivilege();
      setTunStatus(next);
      notify(
        next.elevated
          ? t('overview.tunPrivilegeConfigured', 'TUN privilege configured')
          : t('overview.tunPrivilegeUpdated', 'TUN privilege updated'),
        'success'
      );
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const setOutboundMode = async (mode: OutboundMode | string) => {
    setBusyAction('mode');
    try {
      await client.patchConfigs({ mode });
      void tauriApi.syncOutboundMode(mode).catch(() => {});
      await refreshController();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const activateProfileQuick = async (id: string) => {
    setBusyAction('profile-switch');
    try {
      await tauriApi.activateProfile(id);
      await refreshProfiles();
      if (coreStatus.state === 'running') {
        await refreshController();
      }
      notify(t('profiles.activated', 'Profile activated'), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const refreshActiveSubscription = async (id: string) => {
    setBusyAction('profile-refresh');
    try {
      await tauriApi.refreshProfileSubscription(id);
      await refreshProfiles();
      if (coreStatus.state === 'running') {
        await refreshController();
      }
      notify(t('profiles.refreshed', 'Subscription refreshed'), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const activeProfile = profiles.find((p) => p.active) ?? null;

  return {
    coreStatus,
    controller,
    systemProxy,
    tunStatus,
    samples,
    memorySamples,
    totalDown,
    totalUp,
    connectionsCount,
    memoryInUse,
    coreConfig,
    coreVersion,
    controllerError,
    busyAction,
    profiles,
    activeProfile,
    primaryOutbound,
    topGroups,
    refreshCoreAndSystem,
    refreshController,
    startCore,
    stopCore,
    restartCore,
    toggleSystemProxy,
    toggleTun,
    setupTunPrivilege,
    setOutboundMode,
    activateProfileQuick,
    refreshActiveSubscription,
  };
}
