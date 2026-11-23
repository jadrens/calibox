import { open as openDialog, save as saveDialog } from '@tauri-apps/plugin-dialog';
import { openUrl } from '@tauri-apps/plugin-opener';
import { useAtom, useAtomValue } from 'jotai';
import {
  Archive,
  Check,
  Cloud,
  Copy,
  Cpu,
  Database,
  Download,
  ExternalLink,
  Eye,
  EyeOff,
  FileCode2,
  FolderOpen,
  Globe,
  Keyboard,
  Network,
  Palette,
  RefreshCw,
  RotateCcw,
  ShieldCheck,
  Sliders,
  Upload,
} from 'lucide-react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Button, Modal, SegmentedControl, Switch } from '~/components/shared';
import { tauriApi } from '../../api/tauri';
import { useI18n } from '../../i18n';
import { formatBytes } from '../../modules/overview/utils';
import { formatTimestamp } from '../../modules/profiles/utils';
import { parseLinesList } from '../../modules/rules/utils';
import {
  DEFAULT_PAC_TEMPLATE,
  DEFAULT_WEB_PANEL_URL,
  GEO_PRESETS,
  WEB_PANEL_URL_KEY,
  buildWebPanelUrl,
} from '../../modules/settings/presets';
import {
  appSettingsAtom,
  controllerConfigAtom,
  coreStatusAtom,
  notify,
  systemProxyStatusAtom,
  tunStatusAtom,
  useMihomoClient,
} from '../../store/app';
import {
  ACCENT_PRESETS,
  normalizeHexColor,
  resolveAccentSeed,
} from '../../styles/palette';
import type {
  AppLanguage,
  AppSettings,
  CompiledProfilePreview,
  ConfigOverrides,
  GeoDataPreset,
  ProxyCardDensity,
  ProxyLayoutMode,
  ProxyViewMode,
  ResourceFileInfo,
  ThemeMode,
  WebDavConfig,
} from '../../types/ipc';
import type { LogLevel, MihomoConfig, MihomoConfigPatch, TunStack } from '../../types/mihomo';
import styles from './SettingsPage.module.css';

type SettingsCategory = 'general' | 'network' | 'dns' | 'core' | 'backup' | 'appearance';

interface GeoDraft {
  geoipUrl: string;
  geositeUrl: string;
  mmdbUrl: string;
  asnUrl: string;
}

interface DnsOverridesDraft {
  dnsNameservers?: string;
  dnsFallback?: string;
  fakeIpFilter?: string;
  snifferSkipDomain?: string;
}

const DEFAULT_FAKE_IP_FILTER = [
  '*.lan',
  '*.local',
  '+.msftconnecttest.com',
  '+.msftncsi.com',
  'localhost.ptlogin2.qq.com',
];

const DEFAULT_SNIFFER_SKIP = ['Mijia Cloud', '+.push.apple.com'];

export function SettingsPage() {
  const { t, lang } = useI18n();
  const client = useMihomoClient();
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const controller = useAtomValue(controllerConfigAtom);
  const [sysProxy, setSysProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);

  const [activeCategory, setActiveCategory] = useState<SettingsCategory>('general');
  const [coreConfig, setCoreConfig] = useState<MihomoConfig | null>(null);
  const [portDrafts, setPortDrafts] = useState<
    Partial<Record<'mixed-port' | 'socks-port' | 'port', string>>
  >({});
  const [binaryDraft, setBinaryDraft] = useState<string | null>(null);
  const [bypassDraft, setBypassDraft] = useState<string | null>(null);
  const [pacScriptDraft, setPacScriptDraft] = useState<string | null>(null);
  const [geoDraft, setGeoDraft] = useState<GeoDraft | null>(null);
  const [testUrlDraft, setTestUrlDraft] = useState<string | null>(null);
  const [testTimeoutDraft, setTestTimeoutDraft] = useState<string | null>(null);
  const [dnsDraft, setDnsDraft] = useState<DnsOverridesDraft>({});
  const [webdavDraft, setWebdavDraft] = useState<Partial<WebDavConfig>>({});
  const [showWebdavPass, setShowWebdavPass] = useState(false);

  const [manualHostDraft, setManualHostDraft] = useState<string | null>(null);
  const [manualPortDraft, setManualPortDraft] = useState<string | null>(null);
  const [manualSecretDraft, setManualSecretDraft] = useState<string | null>(null);
  const [customColorDraft, setCustomColorDraft] = useState<string | null>(null);
  const [webPanelUrl, setWebPanelUrl] = useState(
    () => localStorage.getItem(WEB_PANEL_URL_KEY) ?? DEFAULT_WEB_PANEL_URL
  );
  const [geoResources, setGeoResources] = useState<ResourceFileInfo[]>([]);
  const [geoLoading, setGeoLoading] = useState(true);
  const [busyAction, setBusyAction] = useState<string | null>(null);

  const [previewOpen, setPreviewOpen] = useState(false);
  const [previewData, setPreviewData] = useState<CompiledProfilePreview | null>(null);

  const settingsRef = useRef(settings);
  const savedCoreConfigRef = useRef<MihomoConfig | null>(null);

  useEffect(() => {
    settingsRef.current = settings;
  }, [settings]);

  const binaryPathInput = binaryDraft ?? settings.coreBinaryOverride ?? '';
  const bypassInput = bypassDraft ?? settings.systemProxyBypass;
  const pacScriptInput = pacScriptDraft ?? settings.pacScript ?? DEFAULT_PAC_TEMPLATE;
  const geoipInput = geoDraft?.geoipUrl ?? settings.geoSource.geoipUrl ?? '';
  const geositeInput = geoDraft?.geositeUrl ?? settings.geoSource.geositeUrl ?? '';
  const mmdbInput = geoDraft?.mmdbUrl ?? settings.geoSource.mmdbUrl ?? '';
  const asnInput = geoDraft?.asnUrl ?? settings.geoSource.asnUrl ?? '';
  const testUrlInput = testUrlDraft ?? settings.testUrl;
  const testTimeoutInput = testTimeoutDraft ?? String(settings.testTimeoutMs);
  const manualHost = manualHostDraft ?? settings.manualController?.host ?? '127.0.0.1';
  const manualPort = manualPortDraft ?? String(settings.manualController?.port ?? 9090);
  const manualSecret = manualSecretDraft ?? settings.manualController?.secret ?? '';

  const overrides = settings.configOverrides;
  const dnsNameserversInput =
    dnsDraft.dnsNameservers ?? (overrides.dnsNameservers ?? []).join('\n');
  const dnsFallbackInput = dnsDraft.dnsFallback ?? (overrides.dnsFallback ?? []).join('\n');
  const fakeIpFilterInput = dnsDraft.fakeIpFilter ?? (overrides.fakeIpFilter ?? []).join('\n');
  const snifferSkipDomainInput =
    dnsDraft.snifferSkipDomain ?? (overrides.snifferSkipDomain ?? []).join('\n');

  const webdavSaved = settings.webdav ?? {
    url: '',
    username: '',
    password: '',
    fileName: 'calibox-backup.json',
  };
  const webdavUrlInput = webdavDraft.url ?? webdavSaved.url;
  const webdavUsernameInput = webdavDraft.username ?? webdavSaved.username;
  const webdavPasswordInput = webdavDraft.password ?? webdavSaved.password;
  const webdavFileNameInput = webdavDraft.fileName ?? webdavSaved.fileName;

  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);

  const resetAllDrafts = useCallback(() => {
    setBinaryDraft(null);
    setBypassDraft(null);
    setTestUrlDraft(null);
    setTestTimeoutDraft(null);
    setManualHostDraft(null);
    setManualPortDraft(null);
    setManualSecretDraft(null);
    setPacScriptDraft(null);
    setGeoDraft(null);
    setDnsDraft({});
    setWebdavDraft({});
    setCustomColorDraft(null);
  }, []);

  const refreshGeoResources = useCallback(async () => {
    setGeoLoading(true);
    try {
      const list = await tauriApi.listGeoResources();
      setGeoResources(list);
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setGeoLoading(false);
    }
  }, []);

  useEffect(() => {
    let cancelled = false;
    void tauriApi
      .listGeoResources()
      .then((list) => {
        if (!cancelled) setGeoResources(list);
      })
      .catch(() => {})
      .finally(() => {
        if (!cancelled) setGeoLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const refreshCoreConfig = useCallback(async () => {
    if (coreStatus.state !== 'running') return;
    try {
      const cfg = await client.getConfigs();
      savedCoreConfigRef.current = cfg;
      setCoreConfig(cfg);
      setPortDrafts({});
    } catch {
      // ignore if core is transitioning
    }
  }, [client, coreStatus.state]);

  useEffect(() => {
    if (coreStatus.state !== 'running') {
      savedCoreConfigRef.current = null;
      return;
    }
    let cancelled = false;
    void client
      .getConfigs()
      .then((cfg) => {
        if (!cancelled) {
          savedCoreConfigRef.current = cfg;
          setCoreConfig(cfg);
          setPortDrafts({});
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
      savedCoreConfigRef.current = null;
      setCoreConfig(null);
      setPortDrafts({});
    };
  }, [client, coreStatus.state]);

  const saveSettings = async (patch: Partial<AppSettings>) => {
    const next = { ...settingsRef.current, ...patch };
    settingsRef.current = next;
    setSettings(next);
    try {
      const saved = await tauriApi.updateAppSettings(next);
      settingsRef.current = saved;
      setSettings(saved);
      return saved;
    } catch (err) {
      notify(String(err), 'error');
      return null;
    }
  };

  const updateOverrides = (patch: Partial<ConfigOverrides>) => {
    const current = settingsRef.current.configOverrides ?? {
      prependRules: [],
      appendRules: [],
    };
    return saveSettings({
      configOverrides: {
        ...current,
        ...patch,
      },
    });
  };

  const patchCore = async (patch: MihomoConfigPatch) => {
    try {
      await client.patchConfigs(patch);
      await refreshCoreConfig();
      notify(tr('Core config updated', '内核配置已更新'), 'success');
    } catch (err) {
      if (savedCoreConfigRef.current) {
        setCoreConfig(savedCoreConfigRef.current);
      }
      notify(String(err), 'error');
    }
  };

  const parsePortInput = (raw: string, minPort: number): number | null => {
    const trimmed = raw.trim();
    if (trimmed === '') return null;
    const parsed = Number(trimmed);
    if (!Number.isInteger(parsed) || parsed < minPort || parsed > 65535) return null;
    return parsed;
  };

  const buildManualController = () => {
    const portNum = parsePortInput(manualPort, 1);
    if (portNum === null) {
      notify(
        tr(
          'Controller port must be an integer between 1 and 65535',
          '控制器端口必须是 1 到 65535 之间的整数'
        ),
        'error'
      );
      return null;
    }
    return {
      host: manualHost.trim() || '127.0.0.1',
      port: portNum,
      secret: manualSecret,
      source: 'manual' as const,
    };
  };

  const buildWebdavConfig = (): WebDavConfig => ({
    url: webdavUrlInput.trim(),
    username: webdavUsernameInput.trim(),
    password: webdavPasswordInput,
    fileName: webdavFileNameInput.trim() || 'calibox-backup.json',
  });

  const handlePortBlur = (
    key: 'mixed-port' | 'socks-port' | 'port',
    rawValue: string,
    minPort: number
  ) => {
    setPortDrafts((d) => {
      const next = { ...d };
      delete next[key];
      return next;
    });
    const saved = savedCoreConfigRef.current;
    const prevVal = saved?.[key];
    const parsed = parsePortInput(rawValue, minPort);
    if (parsed === null) {
      if (saved && prevVal !== undefined) {
        setCoreConfig((c) => (c ? { ...c, [key]: prevVal } : c));
      }
      notify(
        tr(
          `Port must be an integer between ${minPort} and 65535`,
          `端口必须是 ${minPort} 到 65535 之间的整数`
        ),
        'error'
      );
      return;
    }
    if (prevVal === parsed) return;
    setCoreConfig((c) => (c ? { ...c, [key]: parsed } : c));
    void patchCore({ [key]: parsed });
  };

  const handleToggleAutostart = async (enabled: boolean) => {
    try {
      const actual = await tauriApi.setAutostartEnabled(enabled);
      await saveSettings({ autoStartApp: actual });
      notify(
        actual
          ? tr('Launch at login enabled', '已开启开机自启')
          : tr('Launch at login disabled', '已关闭开机自启'),
        'success'
      );
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleToggleSystemProxy = async (enabled: boolean) => {
    try {
      const next = await tauriApi.setSystemProxy(enabled);
      setSysProxy(next);
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleToggleTun = async (enabled: boolean) => {
    try {
      const next = await tauriApi.setTunEnabled(enabled);
      setTunStatus(next);
      await refreshCoreConfig();
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handlePrepareTun = async () => {
    try {
      setBusyAction('tun-priv');
      const next = await tauriApi.prepareTunPrivilege();
      setTunStatus(next);
      notify(
        next.elevated
          ? tr('TUN privilege ready', 'TUN 权限已就绪')
          : next.detail || tr('TUN privilege updated', '已更新 TUN 权限'),
        'success'
      );
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleBrowseBinary = async () => {
    try {
      const selected = await openDialog({ multiple: false });
      if (!selected || Array.isArray(selected)) return;
      setBinaryDraft(null);
      await saveSettings({ coreBinaryOverride: selected });
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleGeoPresetChange = async (preset: GeoDataPreset) => {
    const found = GEO_PRESETS.find((g) => g.id === preset);
    const curGeo = settingsRef.current.geoSource;
    setGeoDraft(null);
    await saveSettings({
      geoSource: {
        preset,
        geoipUrl: found?.geoipUrl ?? curGeo.geoipUrl,
        geositeUrl: found?.geositeUrl ?? curGeo.geositeUrl,
        mmdbUrl: found?.mmdbUrl ?? curGeo.mmdbUrl,
        asnUrl: found?.asnUrl ?? curGeo.asnUrl,
      },
    });
  };

  const updateGeoDraft = (field: keyof GeoDraft, value: string) => {
    setGeoDraft((prev) => ({
      geoipUrl: prev?.geoipUrl ?? settings.geoSource.geoipUrl ?? '',
      geositeUrl: prev?.geositeUrl ?? settings.geoSource.geositeUrl ?? '',
      mmdbUrl: prev?.mmdbUrl ?? settings.geoSource.mmdbUrl ?? '',
      asnUrl: prev?.asnUrl ?? settings.geoSource.asnUrl ?? '',
      [field]: value,
    }));
  };

  const handleOpenAppDir = async (target: 'config' | 'profiles' | 'work' | 'logs') => {
    try {
      await tauriApi.openAppDir(target);
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleExportBackup = async () => {
    try {
      const destPath = await saveDialog({
        defaultPath: 'calibox-backup.json',
        filters: [{ name: 'JSON', extensions: ['json'] }],
      });
      if (!destPath) return;
      setBusyAction('export-backup');
      await tauriApi.exportBackup(destPath);
      notify(t('settings.backupExported', tr('Backup exported', '备份已导出')), 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleRestoreBackup = async () => {
    try {
      const selected = await openDialog({
        multiple: false,
        filters: [{ name: 'JSON', extensions: ['json'] }],
      });
      if (!selected || Array.isArray(selected)) return;
      setBusyAction('restore-backup');
      const restored = await tauriApi.importBackup(selected);
      settingsRef.current = restored;
      setSettings(restored);
      resetAllDrafts();
      void refreshGeoResources();
      notify(t('settings.backupRestored', tr('Backup restored', '备份已恢复')), 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handlePreviewCompiled = async () => {
    try {
      setBusyAction('preview-compiled');
      const preview = await tauriApi.previewCompiledProfile();
      setPreviewData(preview);
      setPreviewOpen(true);
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleCopyPreviewYaml = async () => {
    if (!previewData) return;
    try {
      await navigator.clipboard.writeText(previewData.yaml);
      notify(t('settings.copiedYaml', tr('Compiled YAML copied', '已复制编译后的 YAML')), 'success');
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleApplyDnsPreset = async (dnsNameservers: string[], dnsFallback: string[]) => {
    setDnsDraft((prev) => ({
      ...prev,
      dnsNameservers: undefined,
      dnsFallback: undefined,
    }));
    const saved = await updateOverrides({ dnsNameservers, dnsFallback });
    if (saved) {
      notify(
        t('settings.dnsSnifferSaved', tr('DNS and sniffer overrides saved', 'DNS 与嗅探覆写列表已保存')),
        'success'
      );
    }
  };

  const handleSaveDnsLists = async () => {
    const nextPatch: Partial<ConfigOverrides> = {
      dnsNameservers: parseLinesList(dnsNameserversInput),
      dnsFallback: parseLinesList(dnsFallbackInput),
      fakeIpFilter: parseLinesList(fakeIpFilterInput),
      snifferSkipDomain: parseLinesList(snifferSkipDomainInput),
    };
    setDnsDraft({});
    const saved = await updateOverrides(nextPatch);
    if (saved) {
      notify(
        t('settings.dnsSnifferSaved', tr('DNS and sniffer overrides saved', 'DNS 与嗅探覆写列表已保存')),
        'success'
      );
    }
  };

  const handleSaveWebdav = async () => {
    const cfg = buildWebdavConfig();
    setWebdavDraft({});
    const saved = await saveSettings({ webdav: cfg });
    if (saved) {
      notify(t('settings.webdavSaved', tr('WebDAV settings saved', 'WebDAV 配置已保存')), 'success');
    }
  };

  const handleTestWebdav = async () => {
    try {
      setBusyAction('webdav-test');
      const cfg = buildWebdavConfig();
      const message = await tauriApi.testWebdavConnection(cfg);
      notify(message, 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleUploadWebdav = async () => {
    try {
      setBusyAction('webdav-upload');
      const cfg = buildWebdavConfig();
      setWebdavDraft({});
      await saveSettings({ webdav: cfg });
      const message = await tauriApi.webdavUploadBackup(cfg);
      notify(message, 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleRestoreWebdav = async () => {
    try {
      setBusyAction('webdav-restore');
      const cfg = buildWebdavConfig();
      const restored = await tauriApi.webdavRestoreBackup(cfg);
      settingsRef.current = restored;
      setSettings(restored);
      resetAllDrafts();
      void refreshGeoResources();
      notify(
        t('settings.webdavRestored', tr('Cloud backup restored cleanly', '已从云端备份恢复设置与配置')),
        'success'
      );
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const runCoreAction = async (key: string, fn: () => Promise<unknown>, okMsg: string) => {
    try {
      setBusyAction(key);
      await fn();
      notify(okMsg, 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyAction(null);
    }
  };

  const handleOpenWebPanel = async () => {
    localStorage.setItem(WEB_PANEL_URL_KEY, webPanelUrl);
    const target = buildWebPanelUrl(webPanelUrl, controller);
    try {
      await openUrl(target);
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const isRunning = coreStatus.state === 'running';

  const categories: {
    id: SettingsCategory;
    label: string;
    icon: typeof ShieldCheck;
  }[] = [
    {
      id: 'general',
      label: t('settings.catGeneral', tr('General & System', '常规与系统')),
      icon: ShieldCheck,
    },
    {
      id: 'network',
      label: t('settings.catNetwork', tr('Network & TUN', '网络与 TUN')),
      icon: Network,
    },
    {
      id: 'dns',
      label: t('settings.catDns', tr('DNS, Sniffer & Overrides', 'DNS、嗅探与覆写')),
      icon: Globe,
    },
    {
      id: 'core',
      label: t('settings.catCore', tr('Core & GEO', '内核与 GEO')),
      icon: Cpu,
    },
    {
      id: 'backup',
      label: t('settings.catBackup', tr('Backup & Cloud Sync', '备份与云同步')),
      icon: Archive,
    },
    {
      id: 'appearance',
      label: t('settings.catAppearance', tr('Appearance & Shortcuts', '外观与快捷键')),
      icon: Palette,
    },
  ];

  const shortcutItems: { keys: string[]; label: string }[] = [
    {
      keys: ['Ctrl/Cmd', '1..7'],
      label: t('settings.shortcutSwitchTab', tr('Switch main view tab', '切换左侧主导航页面')),
    },
    {
      keys: ['Ctrl/Cmd + F', '/'],
      label: t('settings.shortcutSearch', tr('Focus page search filter', '聚焦当前页面搜索框')),
    },
    {
      keys: ['Ctrl/Cmd', 'R'],
      label: t('settings.shortcutRefresh', tr('Refresh current page data', '刷新当前页面数据')),
    },
    {
      keys: ['Esc'],
      label: t('settings.shortcutCloseModal', tr('Close active dialog or drawer', '关闭当前弹窗或抽屉')),
    },
  ];

  return (
    <>
      <div className={styles.settingsLayout}>
        <nav
          className={styles.settingsSidebar}
          aria-label={t('nav.settings', tr('Settings', '设置'))}
        >
          {categories.map((cat) => {
            const Icon = cat.icon;
            const active = activeCategory === cat.id;
            return (
              <button
                key={cat.id}
                type="button"
                className={`${styles.settingsNavBtn} ${
                  active ? styles.settingsNavBtnActive : ''
                }`}
                aria-current={active ? 'page' : undefined}
                onClick={() => setActiveCategory(cat.id)}
              >
                <Icon size={16} />
                <span>{cat.label}</span>
              </button>
            );
          })}
        </nav>

        <div className={styles.settingsContent}>
          {activeCategory === 'general' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <ShieldCheck size={18} />
                    <h3 className={styles.cardTitle}>
                      {t('settings.catGeneral', tr('General & System', '常规与系统'))}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Auto-start Core on Launch', '启动应用时自动运行内核')}
                    </span>
                  </div>
                  <Switch
                    checked={settings.autoStartCore}
                    label={tr('Auto-start Core on Launch', '启动应用时自动运行内核')}
                    onChange={(v) => void saveSettings({ autoStartCore: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Launch at Login (Autostart)', '开机自启动')}
                    </span>
                  </div>
                  <Switch
                    checked={settings.autoStartApp}
                    label={tr('Launch at Login (Autostart)', '开机自启动')}
                    onChange={(v) => void handleToggleAutostart(v)}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Silent Start', '静默启动')}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Start minimized to tray without flashing the main window.',
                        '启动时直接最小化到托盘，不闪烁显示主窗口。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(settings.silentStart)}
                    label={tr('Silent Start', '静默启动')}
                    onChange={(v) => void saveSettings({ silentStart: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Auto-Update Subscriptions', '自动更新订阅')}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Periodically refresh enabled subscription profiles in the background.',
                        '在后台定时自动刷新已开启自动更新的订阅配置。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(settings.autoUpdateProfiles)}
                    label={tr('Auto-Update Subscriptions', '自动更新订阅')}
                    onChange={(v) => void saveSettings({ autoUpdateProfiles: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Minimize to Tray on Close', '关闭窗口时最小化到托盘')}
                    </span>
                  </div>
                  <Switch
                    checked={settings.minimizeToTray}
                    label={tr('Minimize to Tray on Close', '关闭窗口时最小化到托盘')}
                    onChange={(v) => void saveSettings({ minimizeToTray: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Auto Lightweight Mode on Close', '关闭时自动进入轻量模式')}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Destroys the WebView to free RAM while keeping the system tray and Mihomo core running.',
                        '销毁 WebView 界面以释放内存，同时保持系统托盘与 Mihomo 内核后台运行。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={settings.lightweightMode}
                    label={tr('Auto Lightweight Mode on Close', '关闭时自动进入轻量模式')}
                    onChange={(v) => void saveSettings({ lightweightMode: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Lightweight Mode Delay', '轻量模式延迟')}
                    </span>
                  </div>
                  <select
                    className={styles.select}
                    aria-label={tr('Lightweight Mode Delay', '轻量模式延迟')}
                    disabled={!settings.lightweightMode}
                    value={settings.lightweightModeDelaySecs}
                    onChange={(e) =>
                      void saveSettings({ lightweightModeDelaySecs: Number(e.target.value) })
                    }
                  >
                    <option value={0}>{tr('Immediate', '立即')}</option>
                    <option value={30}>{tr('30 seconds', '30 秒')}</option>
                    <option value={60}>{tr('1 minute', '1 分钟')}</option>
                    <option value={300}>{tr('5 minutes', '5 分钟')}</option>
                    <option value={600}>{tr('10 minutes', '10 分钟')}</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Window & App Actions', '窗口与应用操作')}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void tauriApi.hideToTray()}
                    >
                      {tr('Hide to Tray', '隐藏到托盘')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void tauriApi.enterLightweightMode()}
                    >
                      {tr('Enter Lightweight Mode', '进入轻量模式')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void tauriApi.quitApp()}
                    >
                      {tr('Quit', '退出应用')}
                    </button>
                  </div>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <FolderOpen size={18} />
                    <h3 className={styles.cardTitle}>
                      {t('settings.appDirs', tr('App Directories', '应用目录'))}
                    </h3>
                  </div>
                </div>
                <div className={styles.actionsGrid}>
                  <button
                    type="button"
                    className={styles.btn}
                    onClick={() => void handleOpenAppDir('config')}
                  >
                    <FolderOpen size={14} />
                    {t('settings.openConfigDir', tr('Open Config Dir', '打开配置目录'))}
                  </button>
                  <button
                    type="button"
                    className={styles.btn}
                    onClick={() => void handleOpenAppDir('profiles')}
                  >
                    <FolderOpen size={14} />
                    {t('settings.openProfilesDir', tr('Open Profiles Dir', '打开订阅配置目录'))}
                  </button>
                  <button
                    type="button"
                    className={styles.btn}
                    onClick={() => void handleOpenAppDir('work')}
                  >
                    <FolderOpen size={14} />
                    {t('settings.openWorkDir', tr('Open Work Dir', '打开工作目录'))}
                  </button>
                  <button
                    type="button"
                    className={styles.btn}
                    onClick={() => void handleOpenAppDir('logs')}
                  >
                    <FolderOpen size={14} />
                    {t('settings.openLogsDir', tr('Open Logs Dir', '打开日志目录'))}
                  </button>
                </div>
              </section>
            </>
          )}

          {activeCategory === 'network' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Network size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('System Proxy & PAC', '系统代理与 PAC')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>{tr('System Proxy', '系统代理')}</span>
                    <span className={styles.rowDesc}>
                      {sysProxy.enabled
                        ? sysProxy.mode === 'pac' && sysProxy.pacUrl
                          ? sysProxy.pacUrl
                          : `${sysProxy.host}:${sysProxy.port}`
                        : tr('Disabled', '已关闭')}
                    </span>
                  </div>
                  <Switch
                    checked={sysProxy.enabled}
                    label={tr('System Proxy', '系统代理')}
                    onChange={(v) => void handleToggleSystemProxy(v)}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.systemProxyMode', tr('System Proxy Mode', '系统代理模式'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Use global HTTP/SOCKS proxy or a local PAC script server.',
                        '选择全局 HTTP/SOCKS 代理或本地 PAC 自动配置脚本。'
                      )}
                    </span>
                  </div>
                  <SegmentedControl<'manual' | 'pac'>
                    value={settings.systemProxyMode ?? 'manual'}
                    options={[
                      { value: 'manual', label: t('settings.proxyModeManual', tr('Manual', '手动')) },
                      { value: 'pac', label: t('settings.proxyModePac', tr('PAC', 'PAC 脚本')) },
                    ]}
                    onChange={(mode) => void saveSettings({ systemProxyMode: mode })}
                  />
                </div>

                {settings.systemProxyMode === 'pac' && (
                  <div className={styles.pacEditorWrap}>
                    <div className={styles.pacHeader}>
                      <span className={styles.rowLabel}>
                        {t('settings.pacScript', tr('PAC Script', 'PAC 脚本'))}
                      </span>
                      {sysProxy.pacUrl && (
                        <span className={`${styles.badge} ${styles.badgeSuccess}`}>
                          {sysProxy.pacUrl}
                        </span>
                      )}
                    </div>
                    <textarea
                      className={styles.pacTextarea}
                      value={pacScriptInput}
                      onChange={(e) => setPacScriptDraft(e.target.value)}
                      spellCheck={false}
                      aria-label={t('settings.pacScript', tr('PAC Script', 'PAC 脚本'))}
                    />
                    <div className={styles.rowControl}>
                      <button
                        type="button"
                        className={styles.btn}
                        onClick={() => setPacScriptDraft(DEFAULT_PAC_TEMPLATE)}
                      >
                        <RotateCcw size={14} />
                        {t('settings.resetPac', tr('Reset Default PAC', '恢复默认 PAC'))}
                      </button>
                      <button
                        type="button"
                        className={`${styles.btn} ${styles.btnPrimary}`}
                        onClick={() => {
                          const nextPac = pacScriptInput;
                          setPacScriptDraft(null);
                          void saveSettings({ pacScript: nextPac }).then((saved) => {
                            if (saved) {
                              notify(
                                t('settings.pacSaved', tr('PAC script saved', 'PAC 脚本已保存')),
                                'success'
                              );
                            }
                          });
                        }}
                      >
                        {t('settings.savePac', tr('Save PAC Script', '保存 PAC 脚本'))}
                      </button>
                    </div>
                  </div>
                )}

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('System Proxy Bypass', '系统代理绕过列表')}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    <input
                      className={`${styles.input} ${styles.inputMd}`}
                      aria-label={tr('System Proxy Bypass', '系统代理绕过列表')}
                      value={bypassInput}
                      onChange={(e) => setBypassDraft(e.target.value)}
                    />
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => {
                        const nextBypass = bypassInput.trim();
                        setBypassDraft(null);
                        void saveSettings({ systemProxyBypass: nextBypass });
                      }}
                    >
                      {tr('Save', '保存')}
                    </button>
                  </div>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <ShieldCheck size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('TUN & Live Network Stack', 'TUN 与实时网络栈')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>{tr('TUN Mode', 'TUN 虚拟网卡模式')}</span>
                    <span className={styles.rowDesc}>
                      <span
                        className={`${styles.badge} ${
                          tunStatus.elevated ? styles.badgeSuccess : ''
                        }`}
                      >
                        {tunStatus.elevated
                          ? tr('Elevated', '已授权')
                          : tr('Needs Privilege', '需提权')}
                        {` · ${tunStatus.method}`}
                      </span>
                      {tunStatus.detail ? ` ${tunStatus.detail}` : ''}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    {!tunStatus.elevated && (
                      <button
                        type="button"
                        className={styles.btn}
                        onClick={() => void handlePrepareTun()}
                        disabled={busyAction === 'tun-priv'}
                      >
                        {tr('Setup TUN Privilege', '配置 TUN 权限')}
                      </button>
                    )}
                    <Switch
                      checked={tunStatus.enabled}
                      disabled={!tunStatus.available}
                      label={tr('TUN Mode', 'TUN 虚拟网卡模式')}
                      onChange={(v) => void handleToggleTun(v)}
                    />
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.bypassPrivateRoute', tr('Bypass Private Routes', '绕过私有网段'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Skip TUN/proxy routing for LAN and RFC1918 private IP ranges.',
                        '强制局域网与私有 IP 网段直连，避免环回与内网不可达。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(overrides.bypassPrivateRoute)}
                    label={t('settings.bypassPrivateRoute', tr('Bypass Private Routes', '绕过私有网段'))}
                    onChange={(v) => void updateOverrides({ bypassPrivateRoute: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('TUN Stack', 'TUN 网络栈')}</span>
                  <select
                    className={styles.select}
                    aria-label={tr('TUN Stack', 'TUN 网络栈')}
                    disabled={!isRunning}
                    value={coreConfig?.tun?.stack ?? 'mixed'}
                    onChange={(e) =>
                      void patchCore({ tun: { stack: e.target.value as TunStack } })
                    }
                  >
                    <option value="system">system</option>
                    <option value="gvisor">gvisor</option>
                    <option value="mixed">mixed</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Ports (Mixed / SOCKS / HTTP)', '代理端口 (Mixed / SOCKS / HTTP)')}
                    </span>
                    <span className={styles.rowDesc}>
                      {isRunning
                        ? tr('Changes apply live to running core', '修改将实时下发到运行中的内核')
                        : tr('Start core to edit live ports', '启动内核后可实时修改端口')}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    {(
                      [
                        ['mixed-port', 1, '7890'],
                        ['socks-port', 0, '7891'],
                        ['port', 0, '7892'],
                      ] as const
                    ).map(([key, minPort, placeholder]) => (
                      <input
                        key={key}
                        type="number"
                        aria-label={key}
                        className={`${styles.input} ${styles.inputSm}`}
                        disabled={!isRunning || !coreConfig}
                        value={portDrafts[key] ?? coreConfig?.[key] ?? ''}
                        placeholder={placeholder}
                        onChange={(e) =>
                          setPortDrafts((d) => ({ ...d, [key]: e.target.value }))
                        }
                        onBlur={(e) => handlePortBlur(key, e.target.value, minPort)}
                      />
                    ))}
                  </div>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Allow LAN', '允许局域网连接')}</span>
                  <Switch
                    checked={Boolean(coreConfig?.['allow-lan'])}
                    disabled={!isRunning}
                    label={tr('Allow LAN', '允许局域网连接')}
                    onChange={(v) => void patchCore({ 'allow-lan': v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>IPv6</span>
                  <Switch
                    checked={Boolean(coreConfig?.ipv6)}
                    disabled={!isRunning}
                    label="IPv6"
                    onChange={(v) => void patchCore({ ipv6: v })}
                  />
                </div>
              </section>
            </>
          )}

          {activeCategory === 'dns' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Globe size={18} />
                    <div>
                      <h3 className={styles.cardTitle}>
                        {t('settings.coreOverrides', tr('Core & Network Overrides', '内核与网络覆写'))}
                      </h3>
                      <span className={styles.cardSubtitle}>
                        {tr(
                          'Compiled cleanly on top of the active profile whenever settings or core reload.',
                          '在设置变更或核心重载时自动合并进当前激活配置文件。'
                        )}
                      </span>
                    </div>
                  </div>
                  <button
                    type="button"
                    className={styles.btn}
                    disabled={busyAction === 'preview-compiled'}
                    onClick={() => void handlePreviewCompiled()}
                  >
                    <FileCode2 size={14} />
                    {t('settings.previewConfig', tr('Preview Compiled Config', '预览编译配置'))}
                  </button>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.dnsEnhancedMode', tr('DNS Enhanced Mode', 'DNS 增强模式'))}
                    </span>
                  </div>
                  <select
                    className={styles.select}
                    aria-label={t('settings.dnsEnhancedMode', tr('DNS Enhanced Mode', 'DNS 增强模式'))}
                    value={overrides.dnsEnhancedMode ?? ''}
                    onChange={(e) =>
                      void updateOverrides({ dnsEnhancedMode: e.target.value || null })
                    }
                  >
                    <option value="">{tr('Default (Profile)', '默认（沿用配置）')}</option>
                    <option value="fake-ip">fake-ip</option>
                    <option value="redir-host">redir-host</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.snifferEnabled', tr('Protocol Sniffer', '协议域名嗅探 (Sniffer)'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Extract TLS/HTTP/QUIC hostnames from traffic for accurate domain routing.',
                        '从流量中提取 TLS/HTTP/QUIC 域名以提升分流规则命中率。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(overrides.snifferEnabled)}
                    label={t('settings.snifferEnabled', tr('Protocol Sniffer', '协议域名嗅探 (Sniffer)'))}
                    onChange={(v) => void updateOverrides({ snifferEnabled: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.unifiedDelay', tr('Unified Delay', '统一延迟测试 (Unified Delay)'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Measure node delay with handshake overhead for more accurate results.',
                        '计算握手耗时以获得更准确的节点延迟。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(overrides.unifiedDelay)}
                    label={t('settings.unifiedDelay', tr('Unified Delay', '统一延迟测试 (Unified Delay)'))}
                    onChange={(v) => void updateOverrides({ unifiedDelay: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.tcpConcurrent', tr('TCP Concurrent', 'TCP 并发连接'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Connect to all resolved IP addresses concurrently and pick the fastest.',
                        '同时尝试连接解析出的所有 IP，优先使用最先响应的链路。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(overrides.tcpConcurrent)}
                    label={t('settings.tcpConcurrent', tr('TCP Concurrent', 'TCP 并发连接'))}
                    onChange={(v) => void updateOverrides({ tcpConcurrent: v })}
                  />
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.findProcessMode', tr('Find Process Mode', '进程匹配模式'))}
                    </span>
                  </div>
                  <select
                    className={styles.select}
                    aria-label={t('settings.findProcessMode', tr('Find Process Mode', '进程匹配模式'))}
                    value={overrides.findProcessMode ?? ''}
                    onChange={(e) =>
                      void updateOverrides({ findProcessMode: e.target.value || null })
                    }
                  >
                    <option value="">{tr('Default (Profile)', '默认（沿用配置）')}</option>
                    <option value="always">always</option>
                    <option value="strict">strict</option>
                    <option value="off">off</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.globalClientFingerprint', tr('Global Client Fingerprint', '全局 TLS 指纹'))}
                    </span>
                  </div>
                  <select
                    className={styles.select}
                    aria-label={t('settings.globalClientFingerprint', tr('Global Client Fingerprint', '全局 TLS 指纹'))}
                    value={overrides.globalClientFingerprint ?? ''}
                    onChange={(e) =>
                      void updateOverrides({ globalClientFingerprint: e.target.value || null })
                    }
                  >
                    <option value="">{tr('Default (Profile)', '默认（沿用配置）')}</option>
                    <option value="chrome">chrome</option>
                    <option value="firefox">firefox</option>
                    <option value="safari">safari</option>
                    <option value="ios">ios</option>
                    <option value="random">random</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Fill Compatible Defaults', '补全兼容默认配置')}
                    </span>
                  </div>
                  <Switch
                    checked={settings.fillCompatibleDefaults}
                    label={tr('Fill Compatible Defaults', '补全兼容默认配置')}
                    onChange={(v) => void saveSettings({ fillCompatibleDefaults: v })}
                  />
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Sliders size={18} />
                    <h3 className={styles.cardTitle}>
                      {t('settings.dnsPresets', tr('DNS Quick Presets', 'DNS 快捷预设'))}
                    </h3>
                  </div>
                </div>

                <div className={styles.presetChips}>
                  <button
                    type="button"
                    className={styles.presetChip}
                    onClick={() =>
                      void handleApplyDnsPreset(
                        ['223.5.5.5', '119.29.29.29'],
                        ['https://1.1.1.1/dns-query', 'https://dns.google/dns-query']
                      )
                    }
                  >
                    {t('settings.presetDomesticDoh', tr('Domestic + DoH Split', '国内直连 + 海外 DoH'))}
                  </button>
                  <button
                    type="button"
                    className={styles.presetChip}
                    onClick={() =>
                      void handleApplyDnsPreset(
                        ['https://1.1.1.1/dns-query', 'https://8.8.8.8/dns-query'],
                        []
                      )
                    }
                  >
                    {t('settings.presetGlobalDoh', tr('Cloudflare + Google DoH', 'Cloudflare + Google DoH'))}
                  </button>
                  <button
                    type="button"
                    className={styles.presetChip}
                    onClick={() => void handleApplyDnsPreset([], [])}
                  >
                    {t('settings.presetClearDns', tr('Clear Custom DNS', '清空自定义 DNS'))}
                  </button>
                </div>

                <div className={styles.overrideGrid}>
                  <div className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.dnsNameservers', tr('DNS Nameservers (nameserver)', '主 DNS 服务器 (nameserver)'))}
                    </span>
                    <textarea
                      className={styles.linesTextarea}
                      aria-label={t('settings.dnsNameservers', tr('DNS Nameservers (nameserver)', '主 DNS 服务器 (nameserver)'))}
                      placeholder={'223.5.5.5\n119.29.29.29'}
                      spellCheck={false}
                      value={dnsNameserversInput}
                      onChange={(e) =>
                        setDnsDraft((prev) => ({ ...prev, dnsNameservers: e.target.value }))
                      }
                    />
                  </div>

                  <div className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.dnsFallback', tr('DNS Fallback (fallback)', '后备 DNS 服务器 (fallback)'))}
                    </span>
                    <textarea
                      className={styles.linesTextarea}
                      aria-label={t('settings.dnsFallback', tr('DNS Fallback (fallback)', '后备 DNS 服务器 (fallback)'))}
                      placeholder={'https://1.1.1.1/dns-query\nhttps://dns.google/dns-query'}
                      spellCheck={false}
                      value={dnsFallbackInput}
                      onChange={(e) =>
                        setDnsDraft((prev) => ({ ...prev, dnsFallback: e.target.value }))
                      }
                    />
                  </div>

                  <div className={styles.field}>
                    <div className={styles.pacHeader}>
                      <span className={styles.fieldLabel}>
                        {t('settings.fakeIpFilter', tr('Fake-IP Filter (fake-ip-filter)', 'Fake-IP 过滤列表 (fake-ip-filter)'))}
                      </span>
                      <button
                        type="button"
                        className={styles.presetChip}
                        onClick={() =>
                          setDnsDraft((prev) => ({
                            ...prev,
                            fakeIpFilter: DEFAULT_FAKE_IP_FILTER.join('\n'),
                          }))
                        }
                      >
                        {t('settings.fillCommon', tr('Fill Common', '填入常见列表'))}
                      </button>
                    </div>
                    <textarea
                      className={styles.linesTextarea}
                      aria-label={t('settings.fakeIpFilter', tr('Fake-IP Filter (fake-ip-filter)', 'Fake-IP 过滤列表 (fake-ip-filter)'))}
                      placeholder={'*.lan\n*.local\n+.msftconnecttest.com'}
                      spellCheck={false}
                      value={fakeIpFilterInput}
                      onChange={(e) =>
                        setDnsDraft((prev) => ({ ...prev, fakeIpFilter: e.target.value }))
                      }
                    />
                  </div>

                  <div className={styles.field}>
                    <div className={styles.pacHeader}>
                      <span className={styles.fieldLabel}>
                        {t('settings.snifferSkipDomain', tr('Sniffer Skip Domains (skip-domain)', '嗅探跳过域名 (skip-domain)'))}
                      </span>
                      <button
                        type="button"
                        className={styles.presetChip}
                        onClick={() =>
                          setDnsDraft((prev) => ({
                            ...prev,
                            snifferSkipDomain: DEFAULT_SNIFFER_SKIP.join('\n'),
                          }))
                        }
                      >
                        {t('settings.fillCommon', tr('Fill Common', '填入常见列表'))}
                      </button>
                    </div>
                    <textarea
                      className={styles.linesTextarea}
                      aria-label={t('settings.snifferSkipDomain', tr('Sniffer Skip Domains (skip-domain)', '嗅探跳过域名 (skip-domain)'))}
                      placeholder={'Mijia Cloud\n+.push.apple.com'}
                      spellCheck={false}
                      value={snifferSkipDomainInput}
                      onChange={(e) =>
                        setDnsDraft((prev) => ({ ...prev, snifferSkipDomain: e.target.value }))
                      }
                    />
                  </div>
                </div>

                <div className={styles.rowControl}>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnPrimary}`}
                    onClick={() => void handleSaveDnsLists()}
                  >
                    {t('settings.saveDnsSniffer', tr('Save DNS & Sniffer Lists', '保存 DNS 与嗅探列表'))}
                  </button>
                </div>
              </section>
            </>
          )}

          {activeCategory === 'core' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Cpu size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('Core Binary & Runtime Controls', '内核程序与运行控制')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Core Binary Override', '内核二进制路径覆盖')}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Leave empty to use bundled sidecar or system mihomo.',
                        '留空则使用内置 sidecar 或系统 PATH 中的 mihomo。'
                      )}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    <input
                      className={`${styles.input} ${styles.inputMd}`}
                      aria-label={tr('Core Binary Override', '内核二进制路径覆盖')}
                      value={binaryPathInput}
                      onChange={(e) => setBinaryDraft(e.target.value)}
                      placeholder="/usr/bin/mihomo"
                    />
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void handleBrowseBinary()}
                    >
                      <FolderOpen size={14} />
                      {tr('Browse', '浏览')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => {
                        const nextVal = binaryPathInput.trim() || null;
                        setBinaryDraft(null);
                        void saveSettings({ coreBinaryOverride: nextVal });
                      }}
                    >
                      {tr('Save', '保存')}
                    </button>
                  </div>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Sniffing', '域名嗅探 (Sniffing)')}</span>
                  <Switch
                    checked={Boolean(coreConfig?.sniffing)}
                    disabled={!isRunning}
                    label={tr('Sniffing', '域名嗅探 (Sniffing)')}
                    onChange={(v) => void patchCore({ sniffing: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Log Level', '日志级别')}</span>
                  <select
                    className={styles.select}
                    aria-label={tr('Log Level', '日志级别')}
                    disabled={!isRunning}
                    value={coreConfig?.['log-level'] ?? 'info'}
                    onChange={(e) =>
                      void patchCore({ 'log-level': e.target.value as LogLevel })
                    }
                  >
                    <option value="silent">silent</option>
                    <option value="error">error</option>
                    <option value="warning">warning</option>
                    <option value="info">info</option>
                    <option value="debug">debug</option>
                  </select>
                </div>

                <div className={styles.subGroup}>
                  <h4 className={styles.subTitle}>{tr('Core Actions', '内核操作')}</h4>
                  <div className={styles.actionsGrid}>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'reload',
                          () => tauriApi.reloadCoreConfig(),
                          tr('Config reloaded', '配置已重载')
                        )
                      }
                    >
                      <RefreshCw size={14} />
                      {tr('Reload Config', '重载配置')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'geo',
                          async () => {
                            await client.upgradeGeo();
                            await refreshGeoResources();
                          },
                          tr('GEO database updated', 'GEO 数据库已更新')
                        )
                      }
                    >
                      {tr('Update GEO', '更新 GEO')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'dns',
                          () => client.flushDnsCache(),
                          tr('DNS cache flushed', 'DNS 缓存已清理')
                        )
                      }
                    >
                      {tr('Flush DNS', '清理 DNS 缓存')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'fakeip',
                          () => client.flushFakeIpCache(),
                          tr('FakeIP cache flushed', 'FakeIP 缓存已清理')
                        )
                      }
                    >
                      {tr('Flush FakeIP', '清理 FakeIP 缓存')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'restart',
                          async () => {
                            const status = await tauriApi.restartCore();
                            setCoreStatus(status);
                          },
                          tr('Core restarted', '内核已重启')
                        )
                      }
                    >
                      {tr('Restart Core', '重启内核')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'upgrade-rel',
                          () => client.upgradeCore('release'),
                          tr('Core upgrade requested (release)', '已请求升级内核 (release)')
                        )
                      }
                    >
                      {tr('Upgrade Core (Release)', '升级内核 (Release)')}
                    </button>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'upgrade-alpha',
                          () => client.upgradeCore('alpha'),
                          tr('Core upgrade requested (alpha)', '已请求升级内核 (alpha)')
                        )
                      }
                    >
                      {tr('Upgrade Core (Alpha)', '升级内核 (Alpha)')}
                    </button>
                  </div>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <ExternalLink size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('External Controller & Web Panel', '外部控制器与 Web 面板')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {tr('Manual Controller Override', '手动覆盖控制器地址')}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr('Active', '当前')}: {coreStatus.controller.host}:
                      {coreStatus.controller.port} ({coreStatus.controller.source})
                    </span>
                  </div>
                  <Switch
                    checked={settings.manualController !== null}
                    label={tr('Manual Controller Override', '手动覆盖控制器地址')}
                    onChange={(enabled) => {
                      if (!enabled) {
                        void saveSettings({ manualController: null });
                        return;
                      }
                      const nextCtrl = buildManualController();
                      if (!nextCtrl) return;
                      void saveSettings({ manualController: nextCtrl });
                    }}
                  />
                </div>

                {settings.manualController && (
                  <div className={styles.row}>
                    <div className={styles.rowControl}>
                      <input
                        className={`${styles.input} ${styles.inputMd}`}
                        aria-label={tr('Controller Host', '控制器主机')}
                        value={manualHost}
                        onChange={(e) => setManualHostDraft(e.target.value)}
                        placeholder="127.0.0.1"
                      />
                      <input
                        type="number"
                        aria-label={tr('Controller Port', '控制器端口')}
                        className={`${styles.input} ${styles.inputSm}`}
                        value={manualPort}
                        onChange={(e) => setManualPortDraft(e.target.value)}
                        placeholder="9090"
                      />
                      <input
                        type="password"
                        aria-label={tr('Controller Secret', '控制器密钥')}
                        className={`${styles.input} ${styles.inputMd}`}
                        value={manualSecret}
                        onChange={(e) => setManualSecretDraft(e.target.value)}
                        placeholder={tr('Secret (optional)', '密钥（可选）')}
                      />
                      <button
                        type="button"
                        className={`${styles.btn} ${styles.btnPrimary}`}
                        onClick={() => {
                          const nextCtrl = buildManualController();
                          if (!nextCtrl) return;
                          setManualHostDraft(null);
                          setManualPortDraft(null);
                          setManualSecretDraft(null);
                          void saveSettings({ manualController: nextCtrl });
                        }}
                      >
                        {tr('Apply', '应用')}
                      </button>
                    </div>
                  </div>
                )}

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>{tr('Web Panel URL', 'Web 面板地址')}</span>
                  </div>
                  <div className={styles.rowControl}>
                    <input
                      className={`${styles.input} ${styles.inputMd}`}
                      aria-label={tr('Web Panel URL', 'Web 面板地址')}
                      value={webPanelUrl}
                      onChange={(e) => setWebPanelUrl(e.target.value)}
                      onBlur={() => localStorage.setItem(WEB_PANEL_URL_KEY, webPanelUrl)}
                    />
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void handleOpenWebPanel()}
                    >
                      <ExternalLink size={14} />
                      {tr('Open Web Panel', '打开 Web 面板')}
                    </button>
                  </div>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Database size={18} />
                    <h3 className={styles.cardTitle}>
                      {t('settings.geoFiles', tr('GEO Data Source & Files', 'GEO 数据源与本地文件'))}
                    </h3>
                  </div>
                  <div className={styles.rowControl}>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={geoLoading}
                      onClick={() => void refreshGeoResources()}
                    >
                      <RefreshCw size={13} />
                      {tr('Refresh', '刷新')}
                    </button>
                    <button
                      type="button"
                      className={`${styles.btn} ${styles.btnPrimary}`}
                      disabled={!isRunning || busyAction !== null}
                      onClick={() =>
                        void runCoreAction(
                          'geo',
                          async () => {
                            await client.upgradeGeo();
                            await refreshGeoResources();
                          },
                          tr('GEO database updated', 'GEO 数据库已更新')
                        )
                      }
                    >
                      {t('settings.upgradeGeo', tr('Upgrade GEO', '升级 GEO'))}
                    </button>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>{tr('Preset', '预设源')}</span>
                  </div>
                  <select
                    className={styles.select}
                    aria-label={tr('Preset', '预设源')}
                    value={settings.geoSource.preset}
                    onChange={(e) =>
                      void handleGeoPresetChange(e.target.value as GeoDataPreset)
                    }
                  >
                    {GEO_PRESETS.map((p) => (
                      <option key={p.id} value={p.id}>
                        {tr(p.labelEn, p.labelZh)}
                      </option>
                    ))}
                  </select>
                </div>

                {settings.geoSource.preset === 'custom' && (
                  <div className={styles.customGeoGrid}>
                    <label className={styles.field}>
                      <span className={styles.fieldLabel}>GeoIP URL</span>
                      <input
                        className={styles.input}
                        value={geoipInput}
                        onChange={(e) => updateGeoDraft('geoipUrl', e.target.value)}
                      />
                    </label>
                    <label className={styles.field}>
                      <span className={styles.fieldLabel}>GeoSite URL</span>
                      <input
                        className={styles.input}
                        value={geositeInput}
                        onChange={(e) => updateGeoDraft('geositeUrl', e.target.value)}
                      />
                    </label>
                    <label className={styles.field}>
                      <span className={styles.fieldLabel}>Country MMDB URL</span>
                      <input
                        className={styles.input}
                        value={mmdbInput}
                        onChange={(e) => updateGeoDraft('mmdbUrl', e.target.value)}
                      />
                    </label>
                    <label className={styles.field}>
                      <span className={styles.fieldLabel}>ASN MMDB URL</span>
                      <input
                        className={styles.input}
                        value={asnInput}
                        onChange={(e) => updateGeoDraft('asnUrl', e.target.value)}
                      />
                    </label>
                    <div>
                      <button
                        type="button"
                        className={`${styles.btn} ${styles.btnPrimary}`}
                        onClick={() => {
                          const nextGeo = {
                            ...settingsRef.current.geoSource,
                            geoipUrl: geoipInput.trim() || null,
                            geositeUrl: geositeInput.trim() || null,
                            mmdbUrl: mmdbInput.trim() || null,
                            asnUrl: asnInput.trim() || null,
                          };
                          setGeoDraft(null);
                          void saveSettings({ geoSource: nextGeo }).then((saved) => {
                            if (saved) {
                              notify(
                                tr('Custom GEO URLs saved', '自定义 GEO 地址已保存'),
                                'success'
                              );
                            }
                          });
                        }}
                      >
                        {tr('Save Custom GEO URLs', '保存自定义 GEO 地址')}
                      </button>
                    </div>
                  </div>
                )}

                {geoLoading && geoResources.length === 0 ? (
                  <span className={styles.rowDesc}>{tr('Loading resources...', '正在加载资源信息...')}</span>
                ) : (
                  <div className={styles.geoResourceList}>
                    {geoResources.map((res) => (
                      <div key={res.name} className={styles.geoResourceRow}>
                        <div className={styles.geoResourceInfo}>
                          <span className={styles.geoResourceName}>{res.name}</span>
                          <span
                            className={`${styles.badge} ${
                              res.exists ? styles.badgeSuccess : styles.badgeWarning
                            }`}
                          >
                            {res.exists ? tr('Ready', '已存在') : tr('Missing', '缺失')}
                          </span>
                        </div>
                        <div className={styles.geoResourceMeta}>
                          <span className="tabular">
                            {res.exists ? formatBytes(res.byteSize) : '—'}
                          </span>
                          {res.modifiedAt && (
                            <span>{formatTimestamp(res.modifiedAt, lang)}</span>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </section>
            </>
          )}

          {activeCategory === 'backup' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Archive size={18} />
                    <div>
                      <h3 className={styles.cardTitle}>
                        {t('settings.backupRestore', tr('Backup & Restore', '备份与恢复'))}
                      </h3>
                      <span className={styles.cardSubtitle}>
                        {tr(
                          'Export or restore settings and profile metadata as a local JSON bundle.',
                          '将应用设置与配置列表导出为本地 JSON 备份文件，或从备份恢复。'
                        )}
                      </span>
                    </div>
                  </div>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.backupDesc', tr('Settings & Profiles Backup', '应用设置与配置备份'))}
                    </span>
                  </div>
                  <div className={styles.rowControl}>
                    <button
                      type="button"
                      className={styles.btn}
                      disabled={busyAction !== null}
                      onClick={() => void handleExportBackup()}
                    >
                      <Download size={14} />
                      {t('settings.exportBackup', tr('Export Backup', '导出备份'))}
                    </button>
                    <button
                      type="button"
                      className={`${styles.btn} ${styles.btnPrimary}`}
                      disabled={busyAction !== null}
                      onClick={() => void handleRestoreBackup()}
                    >
                      <Upload size={14} />
                      {t('settings.restoreBackup', tr('Restore Backup', '恢复备份'))}
                    </button>
                  </div>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Cloud size={18} />
                    <div>
                      <h3 className={styles.cardTitle}>
                        {t('settings.webdavTitle', tr('WebDAV Cloud Sync', 'WebDAV 云同步'))}
                      </h3>
                      <span className={styles.cardSubtitle}>
                        {t(
                          'settings.webdavDesc',
                          tr(
                            'Upload or restore JSON backup bundles directly to Nextcloud, Alist, Jianguoyun, or any WebDAV server.',
                            '支持将设置与配置元数据一键上传至 Nextcloud、Alist、坚果云或任意标准 WebDAV 服务。'
                          )
                        )}
                      </span>
                    </div>
                  </div>
                </div>

                <div className={styles.webdavGrid}>
                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.webdavUrl', tr('WebDAV Endpoint URL', 'WebDAV 服务地址'))}
                    </span>
                    <input
                      className={styles.input}
                      placeholder="https://dav.example.com/calibox/"
                      value={webdavUrlInput}
                      onChange={(e) =>
                        setWebdavDraft((prev) => ({ ...prev, url: e.target.value }))
                      }
                    />
                  </label>

                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.webdavFileName', tr('Backup File Name', '远程备份文件名'))}
                    </span>
                    <input
                      className={styles.input}
                      placeholder="calibox-backup.json"
                      value={webdavFileNameInput}
                      onChange={(e) =>
                        setWebdavDraft((prev) => ({ ...prev, fileName: e.target.value }))
                      }
                    />
                  </label>

                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.webdavUsername', tr('Username', '用户名'))}
                    </span>
                    <input
                      className={styles.input}
                      autoComplete="username"
                      value={webdavUsernameInput}
                      onChange={(e) =>
                        setWebdavDraft((prev) => ({ ...prev, username: e.target.value }))
                      }
                    />
                  </label>

                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>
                      {t('settings.webdavPassword', tr('Password / App Token', '密码 / 应用专用密码'))}
                    </span>
                    <div className={styles.passwordWrap}>
                      <input
                        type={showWebdavPass ? 'text' : 'password'}
                        className={`${styles.input} ${styles.passwordInput}`}
                        autoComplete="current-password"
                        value={webdavPasswordInput}
                        onChange={(e) =>
                          setWebdavDraft((prev) => ({ ...prev, password: e.target.value }))
                        }
                      />
                      <button
                        type="button"
                        className={styles.btn}
                        aria-label={
                          showWebdavPass
                            ? tr('Hide password', '隐藏密码')
                            : tr('Show password', '显示密码')
                        }
                        onClick={() => setShowWebdavPass((v) => !v)}
                      >
                        {showWebdavPass ? <EyeOff size={14} /> : <Eye size={14} />}
                      </button>
                    </div>
                  </label>
                </div>

                <div className={styles.actionsGrid}>
                  <button
                    type="button"
                    className={styles.btn}
                    disabled={busyAction !== null}
                    onClick={() => void handleSaveWebdav()}
                  >
                    {t('settings.webdavSave', tr('Save WebDAV Settings', '保存 WebDAV 配置'))}
                  </button>
                  <button
                    type="button"
                    className={styles.btn}
                    disabled={busyAction !== null || !webdavUrlInput.trim()}
                    onClick={() => void handleTestWebdav()}
                  >
                    {t('settings.webdavTest', tr('Test Connection', '测试连接'))}
                  </button>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnPrimary}`}
                    disabled={busyAction !== null || !webdavUrlInput.trim()}
                    onClick={() => void handleUploadWebdav()}
                  >
                    <Upload size={14} />
                    {t('settings.webdavUpload', tr('Upload to Cloud', '上传到云端'))}
                  </button>
                  <button
                    type="button"
                    className={styles.btn}
                    disabled={busyAction !== null || !webdavUrlInput.trim()}
                    onClick={() => void handleRestoreWebdav()}
                  >
                    <Download size={14} />
                    {t('settings.webdavRestore', tr('Restore from Cloud', '从云端恢复'))}
                  </button>
                </div>
              </section>
            </>
          )}

          {activeCategory === 'appearance' && (
            <>
              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Palette size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('Appearance & Language', '外观与语言')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Theme Mode', '主题模式')}</span>
                  <select
                    className={styles.select}
                    aria-label={tr('Theme Mode', '主题模式')}
                    value={settings.themeMode}
                    onChange={(e) =>
                      void saveSettings({ themeMode: e.target.value as ThemeMode })
                    }
                  >
                    <option value="system">{tr('Follow System', '跟随系统')}</option>
                    <option value="light">{tr('Light', '浅色')}</option>
                    <option value="dark">{tr('Dark', '深色')}</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <div className={styles.rowInfo}>
                    <span className={styles.rowLabel}>
                      {t('settings.pureBlack', tr('Pure Black Dark Mode (AMOLED)', '纯黑深色模式 (AMOLED)'))}
                    </span>
                    <span className={styles.rowDesc}>
                      {tr(
                        'Uses #000000 canvas in dark mode for maximum contrast.',
                        '在深色模式下使用纯黑背景以获得更高对比度。'
                      )}
                    </span>
                  </div>
                  <Switch
                    checked={Boolean(settings.pureBlack)}
                    label={t('settings.pureBlack', tr('Pure Black Dark Mode (AMOLED)', '纯黑深色模式 (AMOLED)'))}
                    onChange={(v) => void saveSettings({ pureBlack: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Accent Color', '主题强调色')}</span>
                  <div className={styles.swatchGrid}>
                    {ACCENT_PRESETS.map((preset) => {
                      const active = settings.accentPreset === preset.id;
                      return (
                        <button
                          key={preset.id}
                          type="button"
                          title={tr(preset.nameEn, preset.nameZh)}
                          aria-label={tr(preset.nameEn, preset.nameZh)}
                          className={`${styles.swatch} ${active ? styles.swatchActive : ''}`}
                          style={{ backgroundColor: preset.seed }}
                          onClick={() => void saveSettings({ accentPreset: preset.id })}
                        >
                          {active && <Check size={14} />}
                        </button>
                      );
                    })}
                    <button
                      type="button"
                      title={t('settings.customAccent', tr('Custom Color', '自定义主题色'))}
                      aria-label={t('settings.customAccent', tr('Custom Color', '自定义主题色'))}
                      className={`${styles.swatch} ${styles.customColorSwatch} ${
                        settings.accentPreset === 'custom' ? styles.swatchActive : ''
                      }`}
                      onClick={() => {
                        const nextHex =
                          normalizeHexColor(settings.customAccentHex) ??
                          resolveAccentSeed(settings.accentPreset, settings.customAccentHex);
                        setCustomColorDraft(null);
                        void saveSettings({ accentPreset: 'custom', customAccentHex: nextHex });
                      }}
                    >
                      {settings.accentPreset === 'custom' && <Check size={14} />}
                    </button>
                  </div>
                </div>

                {settings.accentPreset === 'custom' && (
                  <div className={styles.row}>
                    <span className={styles.rowLabel}>
                      {t('settings.customAccentHex', tr('Custom Accent Hex', '自定义色值'))}
                    </span>
                    <div className={styles.customColorRow}>
                      <input
                        type="color"
                        className={styles.colorPickerInput}
                        aria-label={t('settings.customAccentHex', tr('Custom Accent Hex', '自定义色值'))}
                        value={resolveAccentSeed('custom', settings.customAccentHex)}
                        onChange={(e) => {
                          const normalized = normalizeHexColor(e.target.value);
                          if (normalized) {
                            setCustomColorDraft(null);
                            void saveSettings({
                              accentPreset: 'custom',
                              customAccentHex: normalized,
                            });
                          }
                        }}
                      />
                      <input
                        className={`${styles.input} ${styles.inputSm}`}
                        aria-label={t('settings.customAccentHex', tr('Custom Accent Hex', '自定义色值'))}
                        value={
                          customColorDraft ??
                          resolveAccentSeed('custom', settings.customAccentHex)
                        }
                        placeholder="#E86A28"
                        onChange={(e) => setCustomColorDraft(e.target.value)}
                        onBlur={() => {
                          const normalized = normalizeHexColor(
                            customColorDraft ?? settings.customAccentHex
                          );
                          setCustomColorDraft(null);
                          if (normalized) {
                            void saveSettings({
                              accentPreset: 'custom',
                              customAccentHex: normalized,
                            });
                          } else {
                            notify(
                              tr('Enter a valid hex color like #2563EB', '请输入有效颜色值，如 #2563EB'),
                              'error'
                            );
                          }
                        }}
                      />
                    </div>
                  </div>
                )}

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Language', '界面语言')}</span>
                  <select
                    className={styles.select}
                    aria-label={tr('Language', '界面语言')}
                    value={settings.language}
                    onChange={(e) =>
                      void saveSettings({ language: e.target.value as AppLanguage })
                    }
                  >
                    <option value="system">{tr('Follow System', '跟随系统')}</option>
                    <option value="en">English</option>
                    <option value="zh">简体中文</option>
                  </select>
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Sliders size={18} />
                    <h3 className={styles.cardTitle}>
                      {tr('Proxy Display & Testing', '代理视图与测速')}
                    </h3>
                  </div>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {t('settings.proxyViewMode', tr('Group View Mode', '策略组视图模式'))}
                  </span>
                  <SegmentedControl<ProxyViewMode>
                    value={settings.proxyViewMode ?? 'tab'}
                    options={[
                      { value: 'tab', label: t('proxies.viewTabs', tr('Tabs', '横向标签页')) },
                      { value: 'list', label: t('proxies.viewList', tr('Accordion List', '折叠列表')) },
                    ]}
                    onChange={(mode) => void saveSettings({ proxyViewMode: mode })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {t('settings.proxyCardDensity', tr('Node Card Density', '节点卡片密度'))}
                  </span>
                  <select
                    className={styles.select}
                    aria-label={t('settings.proxyCardDensity', tr('Node Card Density', '节点卡片密度'))}
                    value={settings.proxyCardDensity ?? 'standard'}
                    onChange={(e) =>
                      void saveSettings({ proxyCardDensity: e.target.value as ProxyCardDensity })
                    }
                  >
                    <option value="comfortable">
                      {t('proxies.densityComfortable', tr('Comfortable', '宽松'))}
                    </option>
                    <option value="standard">
                      {t('proxies.densityStandard', tr('Standard', '标准'))}
                    </option>
                    <option value="minimal">
                      {t('proxies.densityMinimal', tr('Minimal', '紧凑'))}
                    </option>
                  </select>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Layout Mode', '卡片布局')}</span>
                  <select
                    className={styles.select}
                    aria-label={tr('Layout Mode', '卡片布局')}
                    value={settings.proxyLayout}
                    onChange={(e) =>
                      void saveSettings({ proxyLayout: e.target.value as ProxyLayoutMode })
                    }
                  >
                    <option value="auto">{tr('Auto', '自适应')}</option>
                    <option value="list">{tr('List (1 Column)', '列表（单列）')}</option>
                    <option value="grid">{tr('Grid (2+ Columns)', '网格（多列）')}</option>
                  </select>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {tr('Fold [tag] Group Drawers', '折叠 [tag] 策略组抽屉')}
                  </span>
                  <Switch
                    checked={settings.foldGroups}
                    label={tr('Fold [tag] Group Drawers', '折叠 [tag] 策略组抽屉')}
                    onChange={(v) => void saveSettings({ foldGroups: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {tr('Fold {tag} Relay Variants', '折叠 {tag} 中继节点')}
                  </span>
                  <Switch
                    checked={settings.foldRelays}
                    label={tr('Fold {tag} Relay Variants', '折叠 {tag} 中继节点')}
                    onChange={(v) => void saveSettings({ foldRelays: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {tr('Allow Direct Landing Nodes', '允许直接选择落地节点')}
                  </span>
                  <Switch
                    checked={settings.allowDirectLanding}
                    label={tr('Allow Direct Landing Nodes', '允许直接选择落地节点')}
                    onChange={(v) => void saveSettings({ allowDirectLanding: v })}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>{tr('Delay Test URL', '测速 URL')}</span>
                  <div className={styles.rowControl}>
                    <input
                      className={`${styles.input} ${styles.inputMd}`}
                      aria-label={tr('Delay Test URL', '测速 URL')}
                      value={testUrlInput}
                      onChange={(e) => setTestUrlDraft(e.target.value)}
                      onBlur={() => {
                        const trimmed = testUrlInput.trim();
                        setTestUrlDraft(null);
                        if (trimmed && trimmed !== settings.testUrl) {
                          void saveSettings({ testUrl: trimmed });
                        }
                      }}
                    />
                  </div>
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {tr('Test Timeout (ms)', '测速超时 (ms)')}
                  </span>
                  <input
                    type="number"
                    aria-label={tr('Test Timeout (ms)', '测速超时 (ms)')}
                    className={`${styles.input} ${styles.inputSm}`}
                    value={testTimeoutInput}
                    onChange={(e) => setTestTimeoutDraft(e.target.value)}
                    onBlur={() => {
                      const ms = Number(testTimeoutInput);
                      setTestTimeoutDraft(null);
                      if (ms >= 500 && ms !== settings.testTimeoutMs) {
                        void saveSettings({ testTimeoutMs: ms });
                      }
                    }}
                  />
                </div>

                <div className={styles.row}>
                  <span className={styles.rowLabel}>
                    {tr(
                      'Auto-close Stale Connections on Switch',
                      '切换节点时自动断开旧连接'
                    )}
                  </span>
                  <Switch
                    checked={settings.autoCloseConnections}
                    label={tr(
                      'Auto-close Stale Connections on Switch',
                      '切换节点时自动断开旧连接'
                    )}
                    onChange={(v) => void saveSettings({ autoCloseConnections: v })}
                  />
                </div>
              </section>

              <section className={styles.cardPanel}>
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleWrap}>
                    <Keyboard size={18} />
                    <h3 className={styles.cardTitle}>
                      {t('settings.shortcutsTitle', tr('Keyboard Shortcuts', '键盘快捷键'))}
                    </h3>
                  </div>
                </div>

                <div className={styles.shortcutGrid}>
                  {shortcutItems.map((item) => (
                    <div key={item.label} className={styles.shortcutRow}>
                      <span>{item.label}</span>
                      <span className={styles.kbdGroup}>
                        {item.keys.map((k) => (
                          <kbd key={k} className={styles.kbd}>
                            {k}
                          </kbd>
                        ))}
                      </span>
                    </div>
                  ))}
                </div>
              </section>
            </>
          )}
        </div>
      </div>

      <Modal
        open={previewOpen}
        title={t(
          'settings.compiledConfigTitle',
          tr('Compiled Runtime Config (config.yaml)', '已编译运行时配置 (config.yaml)')
        )}
        onClose={() => setPreviewOpen(false)}
        footer={
          <>
            <Button variant="outline" onClick={() => void handleCopyPreviewYaml()}>
              <Copy size={14} />
              {t('settings.copyYaml', tr('Copy YAML', '复制 YAML'))}
            </Button>
            <Button variant="primary" onClick={() => setPreviewOpen(false)}>
              {tr('Close', '关闭')}
            </Button>
          </>
        }
      >
        {previewData && (
          <>
            <div className={styles.previewMetaRow}>
              <span className={styles.badge}>
                {tr('Port', '端口')}: {previewData.proxyPort}
              </span>
              <span className={styles.badge}>
                {tr('Rules', '规则')}: {previewData.rulesCount}
              </span>
              <span className={styles.badge}>
                {tr('Proxies', '节点')}: {previewData.proxiesCount}
              </span>
              <span className={styles.badge}>
                {tr('Groups', '策略组')}: {previewData.groupsCount}
              </span>
              <span
                className={`${styles.badge} ${
                  previewData.tunEnabled ? styles.badgeSuccess : ''
                }`}
              >
                TUN: {previewData.tunEnabled ? 'ON' : 'OFF'}
              </span>
            </div>
            <pre className={styles.codePreview}>{previewData.yaml}</pre>
          </>
        )}
      </Modal>
    </>
  );
}
