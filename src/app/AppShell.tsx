import { useAtom, useAtomValue } from 'jotai';
import {
  Activity,
  Feather,
  FileCode2,
  Globe,
  Minimize2,
  Monitor,
  Moon,
  Network,
  Play,
  Route,
  ScrollText,
  Settings,
  Square,
  Sun,
} from 'lucide-react';
import { type ComponentType, useCallback, useEffect, useRef, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { ConnectionsPage } from '~/components/connections/ConnectionsPage';
import { LogsPage } from '~/components/logs/LogsPage';
import { OverviewPage } from '~/components/overview/OverviewPage';
import { ProfilesPage } from '~/components/profiles/ProfilesPage';
import { ProxiesPage } from '~/components/proxies/ProxiesPage';
import { RulesPage } from '~/components/rules/RulesPage';
import { SettingsPage } from '~/components/settings/SettingsPage';
import { Badge, Button, ToastHost } from '~/components/shared';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  appSettingsAtom,
  controllerConfigAtom,
  coreStatusAtom,
  notify,
  systemProxyStatusAtom,
  tunStatusAtom,
  type AppTab,
} from '~/store/app';
import { applyThemePalette } from '~/styles/palette';
import type { CoreRunState, DeepLinkImportPayload, ThemeMode } from '~/types/ipc';

const NAV_ITEMS: Array<{ id: AppTab; labelKey: string; icon: typeof Activity }> = [
  { id: 'overview', labelKey: 'nav.overview', icon: Activity },
  { id: 'proxies', labelKey: 'nav.proxies', icon: Globe },
  { id: 'rules', labelKey: 'nav.rules', icon: Route },
  { id: 'profiles', labelKey: 'nav.profiles', icon: FileCode2 },
  { id: 'connections', labelKey: 'nav.connections', icon: Network },
  { id: 'logs', labelKey: 'nav.logs', icon: ScrollText },
  { id: 'settings', labelKey: 'nav.settings', icon: Settings },
];

const TAB_COMPONENTS: Record<AppTab, ComponentType> = {
  overview: OverviewPage,
  proxies: ProxiesPage,
  rules: RulesPage,
  profiles: ProfilesPage,
  connections: ConnectionsPage,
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
  const [systemProxy, setSystemProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const [busyCoreToggle, setBusyCoreToggle] = useState(false);
  const tRef = useRef(t);

  useEffect(() => {
    tRef.current = t;
  }, [t]);

  const switchTab = useCallback(
    (tab: AppTab) => {
      setMountedTabs((prev) => (prev.includes(tab) ? prev : [...prev, tab]));
      setActiveTab(tab);
    },
    [setActiveTab]
  );

  // Hydrate initial backend state & subscribe to Tauri events
  useEffect(() => {
    let disposed = false;
    const timers: number[] = [];

    void tauriApi.getAppSettings().then(setSettings).catch(() => {});
    void tauriApi.getCoreStatus().then(setCoreStatus).catch(() => {});
    void tauriApi.getSystemProxyStatus().then(setSystemProxy).catch(() => {});
    void tauriApi.getTunStatus().then(setTunStatus).catch(() => {});

    const handleDeepLink = (payload: DeepLinkImportPayload) => {
      if (disposed) return;
      switchTab('profiles');
      const timer = window.setTimeout(() => {
        if (!disposed) {
          window.dispatchEvent(new CustomEvent('calibox:deep-link-profile', { detail: payload }));
        }
      }, 50);
      timers.push(timer);
      notify(
        tRef.current('profiles.deepLinkReceived', 'Deep link received: {{target}}', {
          target: payload.name || payload.url,
        }),
        'info'
      );
    };

    void tauriApi
      .drainPendingDeepLinks()
      .then((items) => {
        for (const item of items) {
          handleDeepLink(item);
        }
      })
      .catch(() => {});

    let unlistenCore: (() => void) | undefined;
    let unlistenSys: (() => void) | undefined;
    let unlistenTun: (() => void) | undefined;
    let unlistenDeepLink: (() => void) | undefined;
    let unlistenOutboundMode: (() => void) | undefined;
    let unlistenProxiesUpdated: (() => void) | undefined;
    let unlistenTrayCopyEnv: (() => void) | undefined;

    void tauriApi
      .onCoreStatusChanged((ev) => {
        setCoreStatus(ev.status);
        setTunStatus((prev) => ({ ...prev, enabled: ev.status.tunEnabled }));
      })
      .then((u) => {
        if (disposed) u();
        else unlistenCore = u;
      });
    void tauriApi
      .onSystemProxyChanged(setSystemProxy)
      .then((u) => {
        if (disposed) u();
        else unlistenSys = u;
      });
    void tauriApi
      .onTunStatusChanged(setTunStatus)
      .then((u) => {
        if (disposed) u();
        else unlistenTun = u;
      });
    void tauriApi
      .onDeepLinkImport((payload) => {
        handleDeepLink(payload);
      })
      .then((u) => {
        if (disposed) u();
        else unlistenDeepLink = u;
      })
      .catch(() => {});
    void tauriApi
      .onOutboundModeChanged(() => {
        window.dispatchEvent(new CustomEvent('calibox:refresh'));
      })
      .then((u) => {
        if (disposed) u();
        else unlistenOutboundMode = u;
      })
      .catch(() => {});
    void tauriApi
      .onProxiesUpdated(() => {
        window.dispatchEvent(new CustomEvent('calibox:refresh'));
      })
      .then((u) => {
        if (disposed) u();
        else unlistenProxiesUpdated = u;
      })
      .catch(() => {});
    void tauriApi
      .onTrayCopyProxyEnv((payload) => {
        void navigator.clipboard?.writeText?.(payload.command).catch(() => {});
        notify(tRef.current('overview.envCopied', 'Copied proxy environment commands'), 'success');
      })
      .then((u) => {
        if (disposed) u();
        else unlistenTrayCopyEnv = u;
      })
      .catch(() => {});

    return () => {
      disposed = true;
      for (const timer of timers) {
        window.clearTimeout(timer);
      }
      unlistenCore?.();
      unlistenSys?.();
      unlistenTun?.();
      unlistenDeepLink?.();
      unlistenOutboundMode?.();
      unlistenProxiesUpdated?.();
      unlistenTrayCopyEnv?.();
    };
  }, [setSettings, setCoreStatus, setSystemProxy, setTunStatus, switchTab]);

  // Apply Material 3 CIE L* theme palette
  useEffect(() => {
    const media = window.matchMedia('(prefers-color-scheme: dark)');
    const sync = () => {
      const dark =
        settings.themeMode === 'dark' || (settings.themeMode === 'system' && media.matches);
      applyThemePalette(settings.accentPreset, dark, {
        pureBlack: settings.pureBlack,
        customAccentHex: settings.customAccentHex,
      });
    };
    sync();
    media.addEventListener('change', sync);
    return () => media.removeEventListener('change', sync);
  }, [settings.themeMode, settings.accentPreset, settings.pureBlack, settings.customAccentHex]);

  // Keyboard shortcuts: Ctrl/Cmd + 1..7, Ctrl/Cmd + F or /, Ctrl/Cmd + R
  useEffect(() => {
    const isEditableElement = (el: Element | null): boolean => {
      if (!el) return false;
      const tag = el.tagName;
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true;
      return el instanceof HTMLElement && el.isContentEditable;
    };

    const focusSearchInput = () => {
      if (document.querySelector('[role="dialog"], [aria-modal="true"]')) {
        return false;
      }
      const candidates = document.querySelectorAll<HTMLElement>('[data-search-input="true"]');
      for (const target of candidates) {
        if (target.offsetParent !== null) {
          target.focus();
          return true;
        }
      }
      return false;
    };

    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.isComposing) return;

      if (ev.key === '/' && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
        if (isEditableElement(document.activeElement)) return;
        if (focusSearchInput()) {
          ev.preventDefault();
        }
        return;
      }

      if (!(ev.ctrlKey || ev.metaKey) || ev.altKey || ev.shiftKey) return;

      const lowerKey = ev.key.toLowerCase();
      if (lowerKey === 'f') {
        ev.preventDefault();
        focusSearchInput();
        return;
      }

      if (lowerKey === 'r') {
        ev.preventDefault();
        window.dispatchEvent(new CustomEvent('calibox:refresh'));
        return;
      }

      const idx = Number.parseInt(ev.key, 10) - 1;
      if (idx >= 0 && idx < NAV_ITEMS.length) {
        ev.preventDefault();
        switchTab(NAV_ITEMS[idx].id);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [switchTab]);

  const currentNav = NAV_ITEMS.find((item) => item.id === activeTab) ?? NAV_ITEMS[0];
  const isRunning = coreStatus.state === 'running';
  const isTransitioning = coreStatus.state === 'starting' || coreStatus.state === 'stopping';
  const statusLabel = t(CORE_STATUS_KEYS[coreStatus.state] ?? 'status.stopped');
  const errorTitle = coreStatus.state === 'error' ? (coreStatus.error ?? undefined) : undefined;
  const tabsToRender = mountedTabs.includes(activeTab) ? mountedTabs : [...mountedTabs, activeTab];
  const dotColor = isRunning
    ? 'var(--success)'
    : coreStatus.state === 'error'
      ? 'var(--danger)'
      : 'var(--text-muted)';

  const handleToggleCoreFromSidebar = async () => {
    if (busyCoreToggle || isTransitioning) return;
    setBusyCoreToggle(true);
    try {
      const next = isRunning ? await tauriApi.stopCore() : await tauriApi.startCore();
      setCoreStatus(next);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyCoreToggle(false);
    }
  };

  const handleCycleTheme = async () => {
    const nextMode: ThemeMode =
      settings.themeMode === 'system'
        ? 'light'
        : settings.themeMode === 'light'
          ? 'dark'
          : 'system';
    const nextSettings = { ...settings, themeMode: nextMode };
    setSettings(nextSettings);
    try {
      const saved = await tauriApi.updateAppSettings(nextSettings);
      setSettings(saved);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const ThemeIcon =
    settings.themeMode === 'light' ? Sun : settings.themeMode === 'dark' ? Moon : Monitor;
  const themeCycleLabel =
    settings.themeMode === 'light'
      ? t('theme.light', 'Theme: Light')
      : settings.themeMode === 'dark'
        ? t('theme.dark', 'Theme: Dark')
        : t('theme.system', 'Theme: System');

  return (
    <div className="app-shell">
      <aside className="app-sidebar">
        <div className="app-brand">
          <img
            src="/app-icon.png"
            alt={t('app.name')}
            className="app-brand-mark"
            style={{ objectFit: 'cover', background: 'transparent' }}
          />
          <div>
            <div className="app-brand-title">{t('app.name')}</div>
            <div className="app-brand-sub" title={errorTitle}>
              {coreStatus.version ?? statusLabel}
            </div>
          </div>
        </div>

        <nav className="app-nav" aria-label="Main navigation">
          {NAV_ITEMS.map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.id}
                type="button"
                className={`app-nav-item ${activeTab === item.id ? 'active' : ''}`}
                aria-current={activeTab === item.id ? 'page' : undefined}
                onClick={() => switchTab(item.id)}
              >
                <Icon size={17} />
                <span>{t(item.labelKey)}</span>
              </button>
            );
          })}
        </nav>

        <div className="app-sidebar-footer-card">
          <div className="app-sidebar-footer-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
              <span
                className={`pulse-dot ${isRunning ? 'running' : ''}`}
                style={{ background: dotColor, color: dotColor }}
              />
              <span
                style={{
                  fontWeight: 600,
                  color: 'var(--text)',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
                title={errorTitle}
              >
                {statusLabel}
              </span>
            </div>
            <button
              type="button"
              className={`app-sidebar-mini-btn ${isRunning ? 'running' : ''}`}
              disabled={busyCoreToggle || isTransitioning}
              title={isRunning ? t('overview.stop') : t('overview.start')}
              aria-label={isRunning ? t('overview.stop') : t('overview.start')}
              onClick={() => void handleToggleCoreFromSidebar()}
            >
              {isRunning ? <Square size={12} /> : <Play size={12} />}
            </button>
          </div>
          <div className="tabular" style={{ fontSize: 11 }}>
            {controller.host}:{controller.port}
          </div>
          {(systemProxy.enabled || tunStatus.enabled) && (
            <div className="app-sidebar-pills">
              {systemProxy.enabled && (
                <Badge tone="accent">{t('overview.sysProxyShort', 'SysProxy')}</Badge>
              )}
              {tunStatus.enabled && <Badge tone="accent">{t('overview.tunShort', 'TUN')}</Badge>}
            </div>
          )}
        </div>
      </aside>

      <main className="app-main">
        <header className="app-header">
          <h1 className="app-header-title" style={{ margin: 0 }}>
            {t(currentNav.labelKey)}
          </h1>
          <div className="app-header-status">
            <span title={errorTitle}>
              {isRunning && coreStatus.version
                ? t('status.connected', undefined, { version: coreStatus.version })
                : statusLabel}
            </span>
            <Button
              size="icon"
              variant="outline"
              title={themeCycleLabel}
              aria-label={themeCycleLabel}
              onClick={() => void handleCycleTheme()}
            >
              <ThemeIcon size={15} />
            </Button>
            <Button
              size="icon"
              variant="outline"
              title={t('window.hideToTray')}
              aria-label={t('window.hideToTray')}
              onClick={() => void tauriApi.hideToTray()}
            >
              <Minimize2 size={15} />
            </Button>
            <Button
              size="icon"
              variant="outline"
              title={t('window.lightweightMode')}
              aria-label={t('window.lightweightMode')}
              onClick={() => void tauriApi.enterLightweightMode()}
            >
              <Feather size={15} />
            </Button>
          </div>
        </header>

        <div className="app-content">
          {tabsToRender.map((tab) => {
            const Page = TAB_COMPONENTS[tab];
            return (
              <div
                key={tab}
                hidden={activeTab !== tab}
                style={{ display: activeTab === tab ? 'contents' : 'none' }}
              >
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
