import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import { AnimatePresence, MotionConfig } from 'motion/react';
import { type ComponentType, type CSSProperties, lazy, startTransition, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Button, ConfirmHost, Field, Modal, Spinner, ToastHost } from '~/components/ui';
import { SPRING } from '~/app/motion';
import { useCoreReleaseCheck } from '~/app/useCoreRelease';
import { ensureLanguage, resolveLanguage, useI18n } from '~/i18n';
import { HomePage } from '~/pages/Home';
import {
  activeTabAtom,
  apiConfigAtom,
  appSettingsAtom,
  attempt,
  captureActiveAtom,
  coreStatusAtom,
  darkThemeAtom,
  geodataDownloadAtom,
  logEntriesAtom,
  logGapNoticeAtom,
  logLevelAtom,
  logLiveActiveAtom,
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
import type { LogEntry } from '~/types/calibox';
import type { CoreStatus, DeepLinkImportPayload } from '~/types/ipc';
import { isPlaintextHttpUrl } from '~/utils/format';
import { ErrorBoundary } from './ErrorBoundary';
import { NAV, Sidebar } from './Sidebar';
import { CoreUpdateDialog } from './CoreUpdateDialog';
import { TunDialog } from './TunDialog';
import { useDocumentVisible, useRefresh } from './useCore';

export const TRAFFIC_SAMPLES = 90;
const LOG_CAP = 600;
const LOG_FLUSH_MS = 120;

const PAGE_LOADERS: Partial<Record<AppTab, () => Promise<{ default: ComponentType }>>> = {
  proxies: () => import('~/pages/Nodes').then((m) => ({ default: m.NodesPage })),
  profiles: () => import('~/pages/Profiles').then((m) => ({ default: m.ProfilesPage })),
  connections: () => import('~/pages/Connections').then((m) => ({ default: m.ConnectionsPage })),
  rules: () => import('~/pages/Rules').then((m) => ({ default: m.RulesPage })),
  logs: () => import('~/pages/Logs').then((m) => ({ default: m.LogsPage })),
  stats: () => import('~/pages/Stats').then((m) => ({ default: m.StatsPage })),
  capture: () => import('~/pages/Capture').then((m) => ({ default: m.CapturePage })),
  settings: () => import('~/pages/Settings').then((m) => ({ default: m.SettingsPage })),
};

const PRELOADED_TABS = new Map<AppTab, Promise<unknown>>();

export function preloadTab(tab: AppTab): Promise<unknown> {
  const existing = PRELOADED_TABS.get(tab);
  if (existing) return existing;
  const loader = PAGE_LOADERS[tab];
  const job = loader ? loader() : Promise.resolve({ default: HomePage });
  PRELOADED_TABS.set(tab, job);
  return job;
}

const NodesPage = lazy(PAGE_LOADERS.proxies!);
const ProfilesPage = lazy(PAGE_LOADERS.profiles!);
const ConnectionsPage = lazy(PAGE_LOADERS.connections!);
const RulesPage = lazy(PAGE_LOADERS.rules!);
const LogsPage = lazy(PAGE_LOADERS.logs!);
const StatsPage = lazy(PAGE_LOADERS.stats!);
const CapturePage = lazy(PAGE_LOADERS.capture!);
const SettingsPage = lazy(PAGE_LOADERS.settings!);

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

export function shouldSurfaceRuntimeCoreFailure(
  wasRunning: boolean,
  status: Pick<CoreStatus, 'state' | 'error'>,
): { nextWasRunning: boolean; alertError: string | null } {
  if (status.state === 'running') {
    return { nextWasRunning: true, alertError: null };
  }
  if (status.state === 'stopped' || status.state === 'stopping') {
    return { nextWasRunning: false, alertError: null };
  }
  if (status.state === 'error') {
    return {
      nextWasRunning: false,
      alertError: wasRunning && status.error ? status.error : null,
    };
  }
  return { nextWasRunning: wasRunning, alertError: null };
}

function useBackendState(selectTab: (tab: AppTab) => void) {
  const { t } = useI18n();
  const setSettings = useSetAtom(appSettingsAtom);
  const setStatus = useSetAtom(coreStatusAtom);
  const setProxy = useSetAtom(systemProxyStatusAtom);
  const setTun = useSetAtom(tunStatusAtom);
  const setPlatform = useSetAtom(platformInfoAtom);
  const setMode = useSetAtom(outboundModeAtom);
  const setLinks = useSetAtom(pendingDeepLinkQueueAtom);
  const setProfiles = useSetAtom(profilesAtom);
  const setGeodata = useSetAtom(geodataDownloadAtom);
  const text = useRef(t);
  text.current = t;
  const wasRunning = useRef(false);

  const applyCoreStatus = (status: CoreStatus) => {
    const { nextWasRunning, alertError } = shouldSurfaceRuntimeCoreFailure(wasRunning.current, status);
    wasRunning.current = nextWasRunning;
    setStatus(status);
    if (alertError) {
      notify(alertError, 'error', 10000);
      selectTab('overview');
    }
  };

  const loadProfiles = () => tauriApi.listProfiles().then((list) => setProfiles(list ?? []), () => setProfiles((prev) => prev ?? []));
  const loadStatus = () => tauriApi.getCoreStatus().then(applyCoreStatus, () => {});
  const loadGeodata = () => tauriApi.getGeodataDownload().then(setGeodata, () => {});
  useRefresh(() => {
    void loadProfiles();
    void loadStatus();
    void loadGeodata();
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
        applyCoreStatus(status);
        setTun((prev) => ({ ...prev, enabled: status.state === 'running' ? status.tunEnabled : prev.enabled }));
      }),
    );
    track(tauriApi.onSystemProxyChanged(setProxy));
    track(tauriApi.onTunStatusChanged(setTun));
    track(tauriApi.onDeepLinkImport(enqueue));
    track(tauriApi.onProfilesUpdated(() => void loadProfiles()));
    track(tauriApi.onGeodataDownload(setGeodata));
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
        const t = text.current;
        notify(t('Terminal proxy command copied'), 'success');
      }),
    );

    void tauriApi.getAppSettings().then(async (next) => {
      await ensureLanguage(resolveLanguage(next.language));
      if (!disposed) setSettings(next);
    }, () => {});
    void loadStatus();
    void loadGeodata();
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
  const { t, lang } = useI18n();
  const windows = useAtomValue(platformInfoAtom)?.platform === 'windows';
  const running = useAtomValue(coreStatusAtom).state === 'running';
  const proxy = useAtomValue(systemProxyStatusAtom).enabled;
  const tun = useAtomValue(tunStatusAtom).enabled;
  const proxyOnly = windows && running && proxy && !tun;
  const text = useRef({ t, lang });
  text.current = { t, lang };

  useEffect(() => {
    if (!proxyOnly) return;
    const timer = window.setTimeout(
      () => {
        const { t, lang } = text.current;
        notify(
          t('Only the system proxy is on, so some apps may leak DNS queries. Turn on TUN to prevent this.'),
          'info',
          9000,
          { label: t('Why'), open: () => attempt(() => tauriApi.openDnsLeakDocs(lang.startsWith('zh'))) },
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
  const logLiveActive = useAtomValue(logLiveActiveAtom);
  const tab = useAtomValue(activeTabAtom);
  const visible = useDocumentVisible();
  const setTraffic = useSetAtom(trafficHistoryAtom);
  const setMemory = useSetAtom(memorySampleAtom);
  const setWarnings = useSetAtom(warningsAtom);
  const setMode = useSetAtom(outboundModeAtom);
  const setCapture = useSetAtom(captureActiveAtom);
  const setLogs = useSetAtom(logEntriesAtom);
  const setLogGap = useSetAtom(logGapNoticeAtom);
  const logsStopped = useRef(false);

  useEffect(() => {
    if (!running) {
      setTraffic([]);
      setMemory({ inuse: 0, oslimit: 0 });
      setWarnings([]);
      setCapture(false);
      logsStopped.current = false;
      setLogGap(false);
      return;
    }
    const syncMeta = () => {
      void caliboxApi.getWarnings(api).then((res) => setWarnings(res.warnings ?? []), () => {});
      void caliboxApi.getCaptureStatus(api).then((res) => setCapture(res.capture_enabled || res.mitm_enabled), () => {});
      void caliboxApi.getConfigs(api).then(
        (cfg) => {
          const mode = String(cfg.mode ?? 'rule').toLowerCase();
          if (isMode(mode)) setMode(mode);
        },
        () => {},
      );
    };
    if (visible) syncMeta();
  }, [api, running, visible, setCapture, setLogGap, setMemory, setMode, setTraffic, setWarnings]);

  useEffect(() => {
    if (!running || !visible || tab !== 'overview') return;
    const stopTraffic = caliboxApi.subscribeTraffic(api, (sample) =>
      setTraffic((prev) => [...prev.slice(1 - TRAFFIC_SAMPLES), sample]),
    );
    const stopMemory = caliboxApi.subscribeMemory(api, setMemory);
    return () => {
      stopTraffic();
      stopMemory();
    };
  }, [api, running, visible, tab, setMemory, setTraffic]);

  useEffect(() => {
    if (!running || !visible || tab !== 'logs' || !logLiveActive || paused) return;
    let pending: LogEntry[] = [];
    let timer: ReturnType<typeof setTimeout> | undefined;
    const flush = () => {
      timer = undefined;
      if (pending.length === 0) return;
      const batch = pending.reverse();
      pending = [];
      setLogs((prev) => {
        const keep = Math.max(0, LOG_CAP - batch.length);
        return batch.length >= LOG_CAP ? batch.slice(0, LOG_CAP) : [...batch, ...prev.slice(0, keep)];
      });
    };
    if (logsStopped.current) setLogGap(true);
    const stop = caliboxApi.subscribeLogs(api, level, (entry) => {
      pending.push(entry);
      if (!timer) {
        timer = setTimeout(flush, LOG_FLUSH_MS);
      }
    });
    return () => {
      stop();
      logsStopped.current = true;
      if (timer) {
        clearTimeout(timer);
        timer = undefined;
      }
      flush();
    };
  }, [api, level, logLiveActive, paused, running, setLogGap, setLogs, tab, visible]);
}

function useTheme() {
  const { lang } = useI18n();
  const { themeMode, accentPreset, pureBlack, customAccentHex, nodeMinWidth } = useAtomValue(appSettingsAtom);
  const setDarkTheme = useSetAtom(darkThemeAtom);
  useEffect(() => {
    document.documentElement.lang = lang;
  }, [lang]);
  useEffect(() => {
    document.documentElement.style.setProperty('--node-min', `${nodeMinWidth}px`);
  }, [nodeMinWidth]);
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const sync = () => {
      const dark = themeMode === 'dark' || (themeMode === 'system' && media.matches);
      const { surfaceContainer, onSurface } = applyThemePalette(accentPreset, dark, { pureBlack, customAccentHex });
      setDarkTheme(dark);
      void tauriApi.setWindowTheme(themeMode, surfaceContainer, onSurface).catch(() => {});
    };
    sync();
    media.addEventListener('change', sync);
    return () => media.removeEventListener('change', sync);
  }, [themeMode, accentPreset, pureBlack, customAccentHex, setDarkTheme]);
}

function useShortcuts(selectTab: (tab: AppTab) => void) {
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
        selectTab(NAV[Number(key) - 1].id);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [selectTab]);
}

function DeepLinkDialog() {
  const { t } = useI18n();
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
          name: name.trim() || t('Imported subscription'),
          url: link?.url ?? '',
          downloadProxy: { mode: 'direct' },
          updateIntervalHours: 24,
          autoUpdate: true,
          activate: !hasProfile,
        }),
      t('Subscription imported'),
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
      title={t('Import this subscription?')}
      onClose={close}
      footer={
        <>
          <Button disabled={busy} onClick={close}>
            {t('Cancel')}
          </Button>
          <Button kind="primary" busy={busy} onClick={() => void confirm()}>
            {busy ? t('Importing…') : t('Import')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <p className="muted">{t('Another program asked for this. Import it only if you trust the source.')}</p>
        <Field label={t('Name')}>
          <input className="input" value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="code">{link.url}</div>
        {isPlaintextHttpUrl(link.url) && (
          <small style={{ color: 'var(--warning)' }}>
            {t('This link uses HTTP instead of HTTPS. Use HTTPS when available.')}
          </small>
        )}
      </div>
    </Modal>}
    </AnimatePresence>
  );
}

export function AppShell() {
  const [tab, setTab] = useAtom(activeTabAtom);
  const selectTab = useCallback(
    (next: AppTab) => {
      void preloadTab(next);
      startTransition(() => setTab(next));
    },
    [setTab],
  );
  useBackendState(selectTab);
  useLiveData();
  useDnsLeakNotice();
  useTheme();
  useShortcuts(selectTab);
  useCoreReleaseCheck();
  useEffect(() => {
    const warm = () => {
      for (const { id } of NAV) void preloadTab(id);
    };
    if (typeof window.requestIdleCallback === 'function') {
      const handle = window.requestIdleCallback(warm, { timeout: 1200 });
      return () => window.cancelIdleCallback(handle);
    }
    const timer = window.setTimeout(warm, 150);
    return () => window.clearTimeout(timer);
  }, []);
  const Current = PAGES[tab];
  const place = NAV.findIndex(({ id }) => id === tab);
  const before = useRef(place);
  const side = useRef(1);
  if (before.current !== place) {
    side.current = Math.sign(place - before.current);
    before.current = place;
  }
  return (
    <MotionConfig reducedMotion="user" transition={SPRING}>
    <div className="app">
      <Sidebar onPreloadTab={(id) => void preloadTab(id)} onSelectTab={selectTab} />
      <main className="app-content">
        <Suspense fallback={<div className="empty"><Spinner /></div>}>
          <div key={tab} className="page page-in" style={{ '--from': `${side.current * 14}px` } as CSSProperties}>
            <ErrorBoundary>
              <Current />
            </ErrorBoundary>
          </div>
        </Suspense>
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
