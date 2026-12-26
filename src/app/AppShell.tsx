import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Activity,
  BarChart3,
  Feather,
  FileCode2,
  Globe,
  Minimize2,
  Monitor,
  Moon,
  MoreHorizontal,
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
import { type ComponentType, useCallback, useEffect, useRef, useState } from 'react';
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
import { Badge, Button, Modal, ToastHost } from '~/components/shared';
import { TunPrivilegeDialog } from '~/components/shared/TunPrivilegeDialog';
import { StatsPage } from '~/components/stats/StatsPage';
import { UsersPage } from '~/components/users/UsersPage';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  apiConfigAtom,
  appSettingsAtom,
  captureActiveAtom,
  coreStatusAtom,
  memorySampleAtom,
  notify,
  outboundModeAtom,
  pendingDeepLinkQueueAtom,
  platformInfoAtom,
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

function cleanVersionText(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const trimmed = raw.replace(/^calibox-core\s+/i, '').trim();
  if (!trimmed) return null;
  return trimmed.startsWith('v') ? trimmed : `v${trimmed}`;
}

export function AppShell() {
  const { t, isZh } = useI18n();
  const [activeTab, setActiveTab] = useAtom(activeTabAtom);
  const [mountedTabs, setMountedTabs] = useState<AppTab[]>(['overview']);
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const setOutboundMode = useSetAtom(outboundModeAtom);
  const setPlatformInfo = useSetAtom(platformInfoAtom);
  const [deepLinkQueue, setDeepLinkQueue] = useAtom(pendingDeepLinkQueueAtom);
  const [systemProxy, setSystemProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const setTrafficHistory = useSetAtom(trafficHistoryAtom);
  const setMemorySample = useSetAtom(memorySampleAtom);
  const [warnings, setWarnings] = useAtom(warningsAtom);
  const captureActive = useAtomValue(captureActiveAtom);

  const [busyCoreToggle, setBusyCoreToggle] = useState(false);
  const [headerMenuOpen, setHeaderMenuOpen] = useState(false);
  const [deepLinkName, setDeepLinkName] = useState('');
  const [importingDeepLink, setImportingDeepLink] = useState(false);
  const headerMenuRef = useRef<HTMLDivElement | null>(null);
  const tRef = useRef(t);
  tRef.current = t;

  const isRunning = coreStatus.state === 'running';

  const switchTab = useCallback(
    (tab: AppTab) => {
      setMountedTabs((prev) => (prev.includes(tab) ? prev : [...prev, tab]));
      setActiveTab(tab);
    },
    [setActiveTab],
  );

  // Hydrate initial backend state & Tauri event listeners strictly once on mount
  useEffect(() => {
    let disposed = false;
    void tauriApi
      .getAppSettings()
      .then((s) => {
        if (!disposed) setSettings(s);
      })
      .catch(() => {});
    void tauriApi
      .getCoreStatus()
      .then((s) => {
        if (!disposed) setCoreStatus(s);
      })
      .catch(() => {});
    void tauriApi
      .getSystemProxyStatus()
      .then((s) => {
        if (!disposed) setSystemProxy(s);
      })
      .catch(() => {});
    void tauriApi
      .getTunStatus()
      .then((s) => {
        if (!disposed) setTunStatus(s);
      })
      .catch(() => {});
    void tauriApi
      .getPlatformInfo()
      .then((info) => {
        if (!disposed) setPlatformInfo(info);
      })
      .catch(() => {});

    const enqueueDeepLink = (payload: DeepLinkImportPayload) => {
      if (disposed || !payload?.url) return;
      setDeepLinkQueue((prev) => (prev.some((item) => item.url === payload.url) ? prev : [...prev, payload]));
    };

    void tauriApi
      .drainPendingDeepLinks()
      .then((items) => {
        if (!items) return;
        for (const item of items) enqueueDeepLink(item);
      })
      .catch(() => {});

    const unsubs: Array<() => void> = [];
    const track = (p: Promise<() => void>) => {
      void p
        .then((u) => {
          if (disposed) u();
          else unsubs.push(u);
        })
        .catch(() => {});
    };

    track(
      tauriApi.onCoreStatusChanged((ev) => {
        setCoreStatus(ev.status);
        setTunStatus((prev) => ({ ...prev, enabled: ev.status.tunEnabled }));
      }),
    );
    track(tauriApi.onSystemProxyChanged(setSystemProxy));
    track(tauriApi.onTunStatusChanged(setTunStatus));
    track(tauriApi.onDeepLinkImport(enqueueDeepLink));
    track(tauriApi.onGeodataDownload((name) => notify(`${tRef.current('geodata.downloading')} ${name}`)));
    track(
      tauriApi.onOutboundModeChanged((p) => {
        const m = p.mode?.toLowerCase();
        if (m === 'rule' || m === 'global' || m === 'direct') {
          setOutboundMode(m);
        }
        window.dispatchEvent(new CustomEvent('calibox:refresh'));
      }),
    );
    track(tauriApi.onProxiesUpdated(() => window.dispatchEvent(new CustomEvent('calibox:refresh'))));
    track(
      tauriApi.onTrayCopyProxyEnv((p) => {
        void navigator.clipboard?.writeText(p.command).catch(() => {});
        notify(tRef.current('overview.envCopied'), 'success');
      }),
    );

    return () => {
      disposed = true;
      for (const u of unsubs) u();
    };
  }, [
    setCoreStatus,
    setDeepLinkQueue,
    setOutboundMode,
    setPlatformInfo,
    setSettings,
    setSystemProxy,
    setTunStatus,
  ]);

  // Sync deep link editable name when queue head changes
  const activeDeepLink = deepLinkQueue[0] ?? null;
  useEffect(() => {
    if (activeDeepLink) {
      setDeepLinkName(activeDeepLink.name || '');
    }
  }, [activeDeepLink]);

  // Close header overflow menu on outside click
  useEffect(() => {
    if (!headerMenuOpen) return;
    const onDocClick = (ev: MouseEvent) => {
      if (headerMenuRef.current && !headerMenuRef.current.contains(ev.target as Node)) {
        setHeaderMenuOpen(false);
      }
    };
    document.addEventListener('mousedown', onDocClick);
    return () => document.removeEventListener('mousedown', onDocClick);
  }, [headerMenuOpen]);

  // Global traffic / memory / warnings / mode subscriptions while core is running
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
    void caliboxApi
      .getConfigs(apiConfig)
      .then((cfg) => {
        const m = String(cfg.mode ?? 'rule').toLowerCase();
        if (m === 'rule' || m === 'global' || m === 'direct') {
          setOutboundMode(m);
        }
      })
      .catch(() => {});

    return () => {
      unsubTraffic();
      unsubMem();
    };
  }, [apiConfig, isRunning, setMemorySample, setOutboundMode, setTrafficHistory, setWarnings]);

  // Sync <html lang> with current language
  useEffect(() => {
    document.documentElement.lang = isZh ? 'zh-CN' : 'en';
  }, [isZh]);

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
      const editable =
        target && (['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName) || target.isContentEditable);

      if (ev.key === '/' && !ev.ctrlKey && !ev.metaKey && !editable) {
        const el = document.querySelector<HTMLElement>('[data-search-input="true"]');
        if (el) {
          ev.preventDefault();
          el.focus();
        }
        return;
      }
      if (!(ev.ctrlKey || ev.metaKey) || ev.altKey || ev.shiftKey) return;
      const k = ev.key.toLowerCase();
      if (k === 'f') {
        const el = document.querySelector<HTMLElement>('[data-search-input="true"]');
        if (el) {
          ev.preventDefault();
          el.focus();
        }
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

  const dismissCurrentDeepLink = () => {
    setDeepLinkQueue((prev) => prev.slice(1));
  };

  const confirmCurrentDeepLink = async () => {
    if (!activeDeepLink || importingDeepLink) return;
    setImportingDeepLink(true);
    try {
      await tauriApi.createSubscriptionProfile({
        name: deepLinkName.trim() || activeDeepLink.name || (isZh ? '外部导入订阅' : 'Imported Subscription'),
        url: activeDeepLink.url,
        downloadProxy: { mode: 'direct' },
        updateIntervalHours: 24,
        autoUpdate: true,
        activate: !coreStatus.activeProfileId,
      });
      dismissCurrentDeepLink();
      switchTab('profiles');
      window.dispatchEvent(new CustomEvent('calibox:refresh'));
      notify(isZh ? '订阅导入成功' : 'Subscription imported', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setImportingDeepLink(false);
    }
  };

  const currentNav = ALL_NAV.find((i) => i.id === activeTab) ?? ALL_NAV[0];
  const statusLabel = t(CORE_STATUS_KEYS[coreStatus.state] ?? 'status.stopped');
  const dotColor = isRunning
    ? 'var(--success)'
    : coreStatus.state === 'error'
      ? 'var(--danger)'
      : 'var(--text-muted)';
  const ThemeIcon = settings.themeMode === 'light' ? Sun : settings.themeMode === 'dark' ? Moon : Monitor;
  const themeTooltip =
    settings.themeMode === 'light'
      ? t('theme.light')
      : settings.themeMode === 'dark'
        ? t('theme.dark')
        : t('theme.system');
  const versionText = cleanVersionText(coreStatus.version);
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
        <span style={{ flex: 1, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
          {t(item.labelKey)}
        </span>
        {item.id === 'capture' && captureActive && (
          <Badge tone="warning">{t('nav.captureLive')}</Badge>
        )}
      </button>
    );
  };

  return (
    <div className="app-shell">
      <aside className="app-sidebar">
        <div className="app-brand">
          <img src="/app-icon.png" alt="Calibox" className="app-brand-mark" />
          <div style={{ minWidth: 0 }}>
            <div className="app-brand-title">{t('app.name')}</div>
            {versionText && <div className="app-brand-sub">{versionText}</div>}
          </div>
        </div>

        <nav className="app-nav" aria-label={isZh ? '主导航' : 'Main navigation'}>
          {NAV_PRIMARY.map(renderNavItem)}
          <div className="app-nav-divider" />
          {NAV_TOOLS.map(renderNavItem)}
        </nav>

        <div className="app-sidebar-footer-card">
          <div className="app-sidebar-footer-top">
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0 }}>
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
              >
                {statusLabel}
              </span>
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 4, flexShrink: 0 }}>
              {isRunning && warnings.length > 0 && (
                <button
                  type="button"
                  className="app-sidebar-notice-btn"
                  title={isZh ? '点击查看概览页运行提醒' : 'Jump to runtime notices on Overview'}
                  aria-label={
                    isZh
                      ? `${warnings.length} 条提醒，点击查看`
                      : `${warnings.length} ${warnings.length === 1 ? 'notice' : 'notices'}, click to view`
                  }
                  onClick={() => {
                    switchTab('overview');
                    requestAnimationFrame(() => {
                      const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
                      document
                        .getElementById('overview-warnings-card')
                        ?.scrollIntoView({ behavior: reduced ? 'auto' : 'smooth', block: 'center' });
                    });
                  }}
                >
                  {isZh
                    ? `${warnings.length} 条提醒`
                    : `${warnings.length} ${warnings.length === 1 ? 'notice' : 'notices'}`}
                </button>
              )}
              {(isRunning || (activeTab !== 'overview' && Boolean(coreStatus.activeProfileId))) && (
                <button
                  type="button"
                  className="app-sidebar-mini-btn"
                  disabled={busyCoreToggle}
                  title={isRunning ? (isZh ? '停止内核' : 'Stop core') : (isZh ? '启动内核' : 'Start core')}
                  aria-label={isRunning ? (isZh ? '停止内核' : 'Stop core') : (isZh ? '启动内核' : 'Start core')}
                  onClick={() => void handleToggleCore()}
                >
                  {isRunning ? <Square size={12} /> : <Play size={12} />}
                </button>
              )}
            </div>
          </div>
          {isRunning && ((systemProxy.active ?? systemProxy.enabled) || tunStatus.enabled) && (
            <div className="app-sidebar-pills">
              {(systemProxy.active ?? systemProxy.enabled) && (
                <Badge>{t('overview.sysProxyShort')}</Badge>
              )}
              {tunStatus.enabled && <Badge>{t('overview.tunShort')}</Badge>}
            </div>
          )}
        </div>
      </aside>

      <main className="app-main">
        <header className="app-header">
          <h1 className="app-header-title">{t(currentNav.labelKey)}</h1>
          <div className="app-header-actions" ref={headerMenuRef}>
            <Button
              size="icon"
              variant="outline"
              title={themeTooltip}
              aria-label={themeTooltip}
              onClick={() => void handleCycleTheme()}
            >
              <ThemeIcon size={15} />
            </Button>
            <Button
              size="icon"
              variant="outline"
              title={t('window.moreActions')}
              aria-label={t('window.moreActions')}
              aria-expanded={headerMenuOpen}
              aria-haspopup="menu"
              onClick={() => setHeaderMenuOpen((v) => !v)}
            >
              <MoreHorizontal size={15} />
            </Button>
            {headerMenuOpen && (
              <div className="m-menu-popover" role="menu">
                <button
                  type="button"
                  role="menuitem"
                  className="m-menu-item"
                  onClick={() => {
                    setHeaderMenuOpen(false);
                    void tauriApi.hideToTray();
                  }}
                >
                  <Minimize2 size={14} />
                  <span>{t('window.hideToTray')}</span>
                </button>
                <button
                  type="button"
                  role="menuitem"
                  className="m-menu-item"
                  onClick={() => {
                    setHeaderMenuOpen(false);
                    void tauriApi.enterLightweightMode();
                  }}
                >
                  <Feather size={14} />
                  <span>{t('window.lightweightMode')}</span>
                </button>
              </div>
            )}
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

      {activeDeepLink && (
        <Modal
          title={t('deeplink.title')}
          onClose={dismissCurrentDeepLink}
          footer={
            <>
              <Button variant="outline" disabled={importingDeepLink} onClick={dismissCurrentDeepLink}>
                {t('common.cancel')}
              </Button>
              <Button
                variant="primary"
                disabled={importingDeepLink}
                onClick={() => void confirmCurrentDeepLink()}
              >
                {t('deeplink.confirm')}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <p style={{ margin: 0, fontSize: 13, color: 'var(--text-muted)' }}>
              {t('deeplink.desc')}
            </p>
            <div>
              <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>
                {t('deeplink.nameLabel')}
              </div>
              <input
                className="m-input"
                value={deepLinkName}
                onChange={(e) => setDeepLinkName(e.target.value)}
                placeholder={isZh ? '输入配置名称' : 'Profile name'}
              />
            </div>
            <div>
              <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>
                {t('deeplink.urlLabel')}
              </div>
              <div className="code-block" style={{ maxHeight: 96 }}>
                {activeDeepLink.url}
              </div>
            </div>
          </div>
        </Modal>
      )}

      <TunPrivilegeDialog />
      <ToastHost />
    </div>
  );
}
