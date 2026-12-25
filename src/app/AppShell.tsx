import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Activity,
  AlertTriangle,
  BarChart3,
  Feather,
  FileCode2,
  Globe,
  Minimize2,
  Monitor,
  Moon,
  Network,
  Play,
  Radar,
  Route,
  ScrollText,
  Settings,
  Square,
  Sun,
  Users,
} from 'lucide-react';
import { type ComponentType, useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { CapturePage } from '~/components/capture/CapturePage';
import { ConnectionsPage } from '~/components/connections/ConnectionsPage';
import { LogsPage } from '~/components/logs/LogsPage';
import { OverviewPage } from '~/components/overview/OverviewPage';
import { ProfilesPage } from '~/components/profiles/ProfilesPage';
import { ProxiesPage } from '~/components/proxies/ProxiesPage';
import { RulesPage } from '~/components/rules/RulesPage';
import { SettingsPage } from '~/components/settings/SettingsPage';
import { Badge, Button, ToastHost } from '~/components/shared';
import { StatsPage } from '~/components/stats/StatsPage';
import { UsersPage } from '~/components/users/UsersPage';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  apiConfigAtom,
  appSettingsAtom,
  captureActiveAtom,
  controllerConfigAtom,
  coreStatusAtom,
  memorySampleAtom,
  notify,
  systemProxyStatusAtom,
  trafficHistoryAtom,
  tunStatusAtom,
  warningsAtom,
  type AppTab,
} from '~/store/app';
import { applyThemePalette } from '~/styles/palette';
import type { CoreRunState, DeepLinkImportPayload, ThemeMode } from '~/types/ipc';

const NAV_PRIMARY: Array<{ id: AppTab; labelKey: string; icon: typeof Activity }> = [
  { id: 'overview', labelKey: 'nav.overview', icon: Activity },
  { id: 'proxies', labelKey: 'nav.proxies', icon: Globe },
  { id: 'profiles', labelKey: 'nav.profiles', icon: FileCode2 },
  { id: 'rules', labelKey: 'nav.rules', icon: Route },
  { id: 'connections', labelKey: 'nav.connections', icon: Network },
];

const NAV_TOOLS: Array<{ id: AppTab; labelKey: string; icon: typeof Activity }> = [
  { id: 'capture', labelKey: 'nav.capture', icon: Radar },
  { id: 'stats', labelKey: 'nav.stats', icon: BarChart3 },
  { id: 'users', labelKey: 'nav.users', icon: Users },
  { id: 'logs', labelKey: 'nav.logs', icon: ScrollText },
  { id: 'settings', labelKey: 'nav.settings', icon: Settings },
];

const ALL_NAV = [...NAV_PRIMARY, ...NAV_TOOLS];

const TAB_COMPONENTS: Record<AppTab, ComponentType> = {
  overview: OverviewPage,
  proxies: ProxiesPage,
  profiles: ProfilesPage,
  rules: RulesPage,
  connections: ConnectionsPage,
  capture: CapturePage,
  stats: StatsPage,
  users: UsersPage,
  logs: LogsPage,
  settings: SettingsPage,
};

const CORE_STATUS_KEYS: Record<CoreRunState, string> = {
  running: 'status.running',
  starting: 'status.starting',
  stopping: 'status.stopping',
  error: 'status.error',
  stopped: 'status.stopped',
};

export function AppShell() {
  const { t } = useI18n();
  const [activeTab, setActiveTab] = useAtom(activeTabAtom);
  const [mountedTabs, setMountedTabs] = useState<AppTab[]>(['overview']);
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const controller = useAtomValue(controllerConfigAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const [systemProxy, setSystemProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const setTrafficHistory = useSetAtom(trafficHistoryAtom);
  const setMemorySample = useSetAtom(memorySampleAtom);
  const [warnings, setWarnings] = useAtom(warningsAtom);
  const captureActive = useAtomValue(captureActiveAtom);
  const [busyCoreToggle, setBusyCoreToggle] = useState(false);

  const isRunning = coreStatus.state === 'running';

  const switchTab = useCallback(
    (tab: AppTab) => {
      setMountedTabs((prev) => (prev.includes(tab) ? prev : [...prev, tab]));
      setActiveTab(tab);
    },
    [setActiveTab],
  );

  // Hydrate initial backend state & Tauri event listeners
  useEffect(() => {
    let disposed = false;
    void tauriApi.getAppSettings().then(setSettings).catch(() => {});
    void tauriApi.getCoreStatus().then(setCoreStatus).catch(() => {});
    void tauriApi.getSystemProxyStatus().then(setSystemProxy).catch(() => {});
    void tauriApi.getTunStatus().then(setTunStatus).catch(() => {});

    const handleDeepLink = (payload: DeepLinkImportPayload) => {
      if (disposed) return;
      switchTab('profiles');
      window.setTimeout(() => {
        window.dispatchEvent(new CustomEvent('calibox:deep-link-profile', { detail: payload }));
      }, 60);
    };

    void tauriApi.drainPendingDeepLinks().then((items) => {
      for (const item of items) handleDeepLink(item);
    }).catch(() => {});

    const unsubs: Array<() => void> = [];
    const track = (p: Promise<() => void>) => {
      void p.then((u) => { if (disposed) u(); else unsubs.push(u); }).catch(() => {});
    };

    track(tauriApi.onCoreStatusChanged((ev) => {
      setCoreStatus(ev.status);
      setTunStatus((prev) => ({ ...prev, enabled: ev.status.tunEnabled }));
    }));
    track(tauriApi.onSystemProxyChanged(setSystemProxy));
    track(tauriApi.onTunStatusChanged(setTunStatus));
    track(tauriApi.onDeepLinkImport(handleDeepLink));
    track(tauriApi.onOutboundModeChanged(() => window.dispatchEvent(new CustomEvent('calibox:refresh'))));
    track(tauriApi.onProxiesUpdated(() => window.dispatchEvent(new CustomEvent('calibox:refresh'))));
    track(tauriApi.onTrayCopyProxyEnv((p) => {
      void navigator.clipboard?.writeText(p.command).catch(() => {});
      notify(t('overview.envCopied'), 'success');
    }));

    return () => {
      disposed = true;
      for (const u of unsubs) u();
    };
  }, [setSettings, setCoreStatus, setSystemProxy, setTunStatus, switchTab, t]);

  // Global traffic / memory / warnings subscriptions while core is running
  useEffect(() => {
    if (!isRunning) {
      setTrafficHistory([]);
      setMemorySample({ inuse: 0, oslimit: 0 });
      setWarnings([]);
      return;
    }
    const unsubTraffic = caliboxApi.subscribeTraffic(apiConfig, (sample) => {
      setTrafficHistory((prev) => [...prev.slice(-39), sample]);
    });
    const unsubMem = caliboxApi.subscribeMemory(apiConfig, setMemorySample);
    void caliboxApi
      .getWarnings(apiConfig)
      .then((res) => setWarnings(res.warnings ?? []))
      .catch(() => {});

    return () => {
      unsubTraffic();
      unsubMem();
    };
  }, [apiConfig, isRunning, setTrafficHistory, setMemorySample, setWarnings]);

  // Apply Material 3 CIE L* palette
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const sync = () => {
      const dark = settings.themeMode === 'dark' || (settings.themeMode === 'system' && media.matches);
      applyThemePalette(settings.accentPreset, dark, {
        pureBlack: settings.pureBlack,
        customAccentHex: settings.customAccentHex,
      });
    };
    sync();
    media.addEventListener('change', sync);
    return () => media.removeEventListener('change', sync);
  }, [settings.themeMode, settings.accentPreset, settings.pureBlack, settings.customAccentHex]);

  // Keyboard shortcuts
  useEffect(() => {
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.isComposing) return;
      const target = ev.target as HTMLElement | null;
      const editable = target && (['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName) || target.isContentEditable);

      if (ev.key === '/' && !ev.ctrlKey && !ev.metaKey && !editable) {
        const el = document.querySelector<HTMLElement>('[data-search-input="true"]');
        if (el) { ev.preventDefault(); el.focus(); }
        return;
      }
      if (!(ev.ctrlKey || ev.metaKey) || ev.altKey || ev.shiftKey) return;
      const k = ev.key.toLowerCase();
      if (k === 'f') {
        const el = document.querySelector<HTMLElement>('[data-search-input="true"]');
        if (el) { ev.preventDefault(); el.focus(); }
      } else if (k === 'r') {
        ev.preventDefault();
        window.dispatchEvent(new CustomEvent('calibox:refresh'));
      } else if (k === '0') {
        ev.preventDefault();
        switchTab('settings');
      } else {
        const idx = Number.parseInt(k, 10) - 1;
        if (idx >= 0 && idx < 9 && ALL_NAV[idx]) {
          ev.preventDefault();
          switchTab(ALL_NAV[idx].id);
        }
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [switchTab]);

  const handleToggleCore = async () => {
    if (busyCoreToggle) return;
    setBusyCoreToggle(true);
    try {
      setCoreStatus(isRunning ? await tauriApi.stopCore() : await tauriApi.startCore());
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyCoreToggle(false);
    }
  };

  const handleCycleTheme = async () => {
    const nextMode: ThemeMode =
      settings.themeMode === 'system' ? 'light' : settings.themeMode === 'light' ? 'dark' : 'system';
    const next = { ...settings, themeMode: nextMode };
    setSettings(next);
    try {
      setSettings(await tauriApi.updateAppSettings(next));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const currentNav = ALL_NAV.find((i) => i.id === activeTab) ?? ALL_NAV[0];
  const statusLabel = t(CORE_STATUS_KEYS[coreStatus.state] ?? 'status.stopped');
  const dotColor = isRunning ? 'var(--success)' : coreStatus.state === 'error' ? 'var(--danger)' : 'var(--text-muted)';
  const ThemeIcon = settings.themeMode === 'light' ? Sun : settings.themeMode === 'dark' ? Moon : Monitor;
  const tabsToRender = mountedTabs.includes(activeTab) ? mountedTabs : [...mountedTabs, activeTab];

  const renderNavItem = (item: (typeof ALL_NAV)[number]) => {
    const Icon = item.icon;
    return (
      <button
        key={item.id}
        type="button"
        className={`app-nav-item ${activeTab === item.id ? 'active' : ''}`}
        aria-current={activeTab === item.id ? 'page' : undefined}
        onClick={() => switchTab(item.id)}
      >
        <Icon size={16} />
        <span style={{ flex: 1 }}>{t(item.labelKey)}</span>
        {item.id === 'capture' && captureActive && <Badge tone="warning">LIVE</Badge>}
      </button>
    );
  };

  return (
    <div className="app-shell">
      <aside className="app-sidebar">
        <div className="app-brand">
          <img src="/app-icon.png" alt="Calibox" className="app-brand-mark" />
          <div>
            <div className="app-brand-title">{t('app.name')}</div>
            <div className="app-brand-sub">{coreStatus.version ?? statusLabel}</div>
          </div>
        </div>

        <nav className="app-nav" aria-label="Main navigation">
          {NAV_PRIMARY.map(renderNavItem)}
          <div className="app-nav-divider" />
          {NAV_TOOLS.map(renderNavItem)}
        </nav>

        <div className="app-sidebar-footer-card">
          <div className="app-sidebar-footer-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0 }}>
              <span className={`pulse-dot ${isRunning ? 'running' : ''}`} style={{ background: dotColor, color: dotColor }} />
              <span style={{ fontWeight: 600, color: 'var(--text)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {statusLabel}
              </span>
            </div>
            <button
              type="button"
              className={`app-sidebar-mini-btn ${isRunning ? 'running' : ''}`}
              disabled={busyCoreToggle}
              onClick={() => void handleToggleCore()}
            >
              {isRunning ? <Square size={11} /> : <Play size={11} />}
            </button>
          </div>
          <div className="tabular" style={{ fontSize: 11 }}>{controller.host}:{controller.port}</div>
          <div className="app-sidebar-pills">
            {systemProxy.enabled && <Badge tone="accent">{t('overview.sysProxyShort')}</Badge>}
            {tunStatus.enabled && <Badge tone="accent">{t('overview.tunShort')}</Badge>}
            {warnings.length > 0 && (
              <button
                type="button"
                className="m-badge m-badge-warning"
                style={{ border: 'none', cursor: 'pointer' }}
                onClick={() => switchTab('overview')}
              >
                <AlertTriangle size={10} />
                {warnings.length}
              </button>
            )}
          </div>
        </div>
      </aside>

      <main className="app-main">
        <header className="app-header">
          <h1 className="app-header-title">{t(currentNav.labelKey)}</h1>
          <div className="app-header-status">
            <span>{isRunning && coreStatus.version ? coreStatus.version : statusLabel}</span>
            <Button size="icon" variant="outline" title={t('theme.system')} onClick={() => void handleCycleTheme()}>
              <ThemeIcon size={15} />
            </Button>
            <Button size="icon" variant="outline" title={t('window.hideToTray')} onClick={() => void tauriApi.hideToTray()}>
              <Minimize2 size={15} />
            </Button>
            <Button size="icon" variant="outline" title={t('window.lightweightMode')} onClick={() => void tauriApi.enterLightweightMode()}>
              <Feather size={15} />
            </Button>
          </div>
        </header>

        <div className="app-content">
          {tabsToRender.map((tab) => {
            const Page = TAB_COMPONENTS[tab];
            return (
              <div key={tab} hidden={activeTab !== tab} style={{ display: activeTab === tab ? 'contents' : 'none' }}>
                <Page />
              </div>
            );
          })}
        </div>
      </main>

      <ToastHost />
    </div>
  );
}
