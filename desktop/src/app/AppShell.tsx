import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import { AnimatePresence, MotionConfig } from 'motion/react';
import { type ComponentType, useEffect, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Button, ConfirmHost, Field, Modal, ToastHost } from '~/components/ui';
import { useI18n } from '~/i18n';
import { CapturePage } from '~/pages/Capture';
import { ConnectionsPage } from '~/pages/Connections';
import { HomePage } from '~/pages/Home';
import { LogsPage } from '~/pages/Logs';
import { NodesPage } from '~/pages/Nodes';
import { ProfilesPage } from '~/pages/Profiles';
import { RulesPage } from '~/pages/Rules';
import { SettingsPage } from '~/pages/Settings';
import { StatsPage } from '~/pages/Stats';
import {
  activeTabAtom,
  apiConfigAtom,
  appSettingsAtom,
  attempt,
  captureActiveAtom,
  coreStatusAtom,
  logEntriesAtom,
  logLevelAtom,
  logPausedAtom,
  memorySampleAtom,
  notify,
  outboundModeAtom,
  pendingDeepLinkQueueAtom,
  platformInfoAtom,
  profilesAtom,
  refreshAll,
  systemProxyStatusAtom,
  trafficHistoryAtom,
  tunStatusAtom,
  warningsAtom,
  type AppTab,
  type OutboundMode,
} from '~/store/app';
import { applyThemePalette } from '~/styles/palette';
import type { DeepLinkImportPayload } from '~/types/ipc';
import { NAV, Sidebar } from './Sidebar';
import { CoreUpdateDialog } from './CoreUpdateDialog';
import { TunDialog } from './TunDialog';
import { useRefresh } from './useCore';

export const TRAFFIC_SAMPLES = 90;

const PAGES: Record<AppTab, ComponentType> = {
  overview: HomePage,
  proxies: NodesPage,
  profiles: ProfilesPage,
  connections: ConnectionsPage,
  rules: RulesPage,
  logs: LogsPage,
  stats: StatsPage,
  capture: CapturePage,
  settings: SettingsPage,
};

const isMode = (value: string): value is OutboundMode => ['rule', 'global', 'direct'].includes(value);

function useBackendState() {
  const { tr } = useI18n();
  const setSettings = useSetAtom(appSettingsAtom);
  const setStatus = useSetAtom(coreStatusAtom);
  const setProxy = useSetAtom(systemProxyStatusAtom);
  const setTun = useSetAtom(tunStatusAtom);
  const setPlatform = useSetAtom(platformInfoAtom);
  const setMode = useSetAtom(outboundModeAtom);
  const setLinks = useSetAtom(pendingDeepLinkQueueAtom);
  const setProfiles = useSetAtom(profilesAtom);
  const text = useRef(tr);
  text.current = tr;

  const loadProfiles = () => tauriApi.listProfiles().then((list) => setProfiles(list ?? []), () => setProfiles((prev) => prev ?? []));
  const loadStatus = () => tauriApi.getCoreStatus().then(setStatus, () => {});
  useRefresh(() => {
    void loadProfiles();
    void loadStatus();
  });

  useEffect(() => {
    let disposed = false;
    const stops: Array<() => void> = [];
    const track = (listener: Promise<() => void>) =>
      void listener.then((stop) => (disposed ? stop() : stops.push(stop)), () => {});
    const enqueue = (link: DeepLinkImportPayload) => {
      if (link?.url) setLinks((prev) => (prev.some((p) => p.url === link.url) ? prev : [...prev, link]));
    };

    track(
      tauriApi.onCoreStatusChanged(({ status }) => {
        setStatus(status);
        setTun((prev) => ({ ...prev, enabled: status.state === 'running' ? status.tunEnabled : prev.enabled }));
      }),
    );
    track(tauriApi.onSystemProxyChanged(setProxy));
    track(tauriApi.onTunStatusChanged(setTun));
    track(tauriApi.onDeepLinkImport(enqueue));
    track(tauriApi.onProfilesUpdated(() => void loadProfiles()));
    track(
      tauriApi.onGeodataDownload((name) =>
        notify(text.current(`首次使用，正在下载 ${name}`, `First use, downloading ${name}`)),
      ),
    );
    track(
      tauriApi.onOutboundModeChanged(({ mode }) => {
        const next = mode?.toLowerCase();
        if (isMode(next)) setMode(next);
        refreshAll();
      }),
    );
    track(tauriApi.onProxiesUpdated(refreshAll));
    track(
      tauriApi.onTrayCopyProxyEnv(({ command }) => {
        void navigator.clipboard?.writeText(command).catch(() => {});
        notify(text.current('已复制终端代理命令', 'Terminal proxy command copied'), 'success');
      }),
    );

    void tauriApi.getAppSettings().then(setSettings, () => {});
    void loadStatus();
    void loadProfiles();
    void tauriApi.getSystemProxyStatus().then(setProxy, () => {});
    void tauriApi.getTunStatus().then(setTun, () => {});
    void tauriApi.getPlatformInfo().then(setPlatform, () => {});
    void tauriApi.drainPendingDeepLinks().then((links) => links?.forEach(enqueue), () => {});

    return () => {
      disposed = true;
      for (const stop of stops) stop();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
}

function useDnsLeakNotice() {
  const { tr, isZh } = useI18n();
  const windows = useAtomValue(platformInfoAtom)?.platform === 'windows';
  const running = useAtomValue(coreStatusAtom).state === 'running';
  const proxy = useAtomValue(systemProxyStatusAtom).enabled;
  const tun = useAtomValue(tunStatusAtom).enabled;
  const proxyOnly = windows && running && proxy && !tun;
  const text = useRef({ tr, isZh });
  text.current = { tr, isZh };

  useEffect(() => {
    if (!proxyOnly) return;
    const timer = window.setTimeout(
      () => {
        const { tr, isZh } = text.current;
        notify(
          tr(
            '当前只开启了系统代理，部分应用的 DNS 查询可能泄漏。开启 TUN 可以防止。',
            'Only the system proxy is on, so some apps may leak DNS queries. Turn on TUN to prevent this.',
          ),
          'info',
          9000,
          { label: tr('为什么', 'Why'), open: () => attempt(() => tauriApi.openDnsLeakDocs(isZh)) },
        );
      },
      1500,
    );
    return () => window.clearTimeout(timer);
  }, [proxyOnly]);
}

function useLiveData() {
  const api = useAtomValue(apiConfigAtom);
  const running = useAtomValue(coreStatusAtom).state === 'running';
  const level = useAtomValue(logLevelAtom);
  const paused = useAtomValue(logPausedAtom);
  const tab = useAtomValue(activeTabAtom);
  const [wantLogs, setWantLogs] = useState(false);
  const setTraffic = useSetAtom(trafficHistoryAtom);
  const setMemory = useSetAtom(memorySampleAtom);
  const setWarnings = useSetAtom(warningsAtom);
  const setMode = useSetAtom(outboundModeAtom);
  const setCapture = useSetAtom(captureActiveAtom);
  const setLogs = useSetAtom(logEntriesAtom);

  useEffect(() => {
    if (!running) {
      setTraffic([]);
      setMemory({ inuse: 0, oslimit: 0 });
      setWarnings([]);
      setCapture(false);
      return;
    }
    const stopTraffic = caliboxApi.subscribeTraffic(api, (sample) =>
      setTraffic((prev) => [...prev.slice(1 - TRAFFIC_SAMPLES), sample]),
    );
    const stopMemory = caliboxApi.subscribeMemory(api, setMemory);
    void caliboxApi.getWarnings(api).then((res) => setWarnings(res.warnings ?? []), () => {});
    void caliboxApi.getCaptureStatus(api).then((res) => setCapture(res.capture_enabled || res.mitm_enabled), () => {});
    void caliboxApi.getConfigs(api).then(
      (cfg) => {
        const mode = String(cfg.mode ?? 'rule').toLowerCase();
        if (isMode(mode)) setMode(mode);
      },
      () => {},
    );
    return () => {
      stopTraffic();
      stopMemory();
    };
  }, [api, running, setCapture, setMemory, setMode, setTraffic, setWarnings]);

  useEffect(() => {
    if (tab === 'logs') setWantLogs(true);
  }, [tab]);

  useEffect(() => {
    if (!running || !wantLogs || paused) return;
    return caliboxApi.subscribeLogs(api, level, (entry) => setLogs((prev) => [entry, ...prev].slice(0, 600)));
  }, [api, level, paused, running, setLogs, wantLogs]);
}

function useTheme() {
  const { isZh } = useI18n();
  const { themeMode, accentPreset, pureBlack, customAccentHex } = useAtomValue(appSettingsAtom);
  const [, rerender] = useState(0);
  useEffect(() => {
    document.documentElement.lang = isZh ? 'zh-CN' : 'en';
  }, [isZh]);
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const sync = () => {
      applyThemePalette(accentPreset, themeMode === 'dark' || (themeMode === 'system' && media.matches), {
        pureBlack,
        customAccentHex,
      });
      rerender((n) => n + 1);
    };
    sync();
    media.addEventListener('change', sync);
    return () => media.removeEventListener('change', sync);
  }, [themeMode, accentPreset, pureBlack, customAccentHex]);
}

function useShortcuts() {
  const setTab = useSetAtom(activeTabAtom);
  useEffect(() => {
    const focusSearch = (e: KeyboardEvent) => {
      const box = document.querySelector<HTMLElement>('[data-search-input="true"]');
      if (!box) return;
      e.preventDefault();
      box.focus();
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.isComposing) return;
      const typing = e.target instanceof HTMLElement && e.target.matches('input, textarea, select');
      const ctrl = (e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey;
      const key = e.key.toLowerCase();
      if (ctrl ? key === 'f' : key === '/' && !typing) return focusSearch(e);
      if (!ctrl) return;
      if (key === 'r') {
        e.preventDefault();
        refreshAll();
      } else if (/^[1-9]$/.test(key)) {
        e.preventDefault();
        setTab(NAV[Number(key) - 1].id);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [setTab]);
}

function DeepLinkDialog() {
  const { tr } = useI18n();
  const [queue, setQueue] = useAtom(pendingDeepLinkQueueAtom);
  const setTab = useSetAtom(activeTabAtom);
  const hasProfile = Boolean(useAtomValue(coreStatusAtom).activeProfileId);
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const link = queue[0];
  useEffect(() => setName(link?.name ?? ''), [link]);
  const close = () => setQueue((prev) => prev.slice(1));
  const confirm = async () => {
    setBusy(true);
    const profile = await attempt(
      () =>
        tauriApi.createSubscriptionProfile({
          name: name.trim() || tr('导入的订阅', 'Imported subscription'),
          url: link?.url ?? '',
          downloadProxy: { mode: 'direct' },
          updateIntervalHours: 24,
          autoUpdate: true,
          activate: !hasProfile,
        }),
      tr('订阅已导入', 'Subscription imported'),
    );
    setBusy(false);
    if (!profile) return;
    close();
    setTab('profiles');
    refreshAll();
  };

  return (
    <AnimatePresence>
    {link && <Modal
      title={tr('导入这个订阅？', 'Import this subscription?')}
      onClose={close}
      footer={
        <>
          <Button disabled={busy} onClick={close}>
            {tr('取消', 'Cancel')}
          </Button>
          <Button kind="primary" disabled={busy} onClick={() => void confirm()}>
            {busy ? tr('正在导入…', 'Importing…') : tr('导入', 'Import')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <p className="muted">{tr('请求来自其他程序，确认来源可信再导入。', 'Another program asked for this. Import it only if you trust the source.')}</p>
        <Field label={tr('名称', 'Name')}>
          <input className="input" value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="code">{link.url}</div>
      </div>
    </Modal>}
    </AnimatePresence>
  );
}

export function AppShell() {
  useBackendState();
  useLiveData();
  useDnsLeakNotice();
  useTheme();
  useShortcuts();
  const tab = useAtomValue(activeTabAtom);
  const Current = PAGES[tab];
  return (
    <MotionConfig reducedMotion="user" transition={{ type: 'spring', bounce: 0.14, visualDuration: 0.32 }}>
    <div className="app">
      <Sidebar />
      <main className="app-content">
        <div key={tab} className="page page-in">
          <Current />
        </div>
      </main>
      <DeepLinkDialog />
      <TunDialog />
      <CoreUpdateDialog />
      <ConfirmHost />
      <ToastHost />
    </div>
    </MotionConfig>
  );
}
