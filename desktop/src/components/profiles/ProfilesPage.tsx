import { getCurrentWebview } from '@tauri-apps/api/webview';
import { open as openDialog, save } from '@tauri-apps/plugin-dialog';
import { useAtom } from 'jotai';
import {
  CheckCircle2,
  ClipboardPaste,
  Code2,
  Copy,
  Download,
  Eye,
  FileUp,
  Pencil,
  Plus,
  RefreshCw,
  Sliders,
  Trash2,
  X,
} from 'lucide-react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { tauriApi } from '../../api/tauri';
import { useI18n } from '../../i18n';
import {
  basenameWithoutExt,
  formatBytes,
  formatHeadersText,
  formatTimestamp,
  getProgressPercent,
  parseHeadersText,
} from '../../modules/profiles/utils';
import { parseLinesList } from '../../modules/rules/utils';
import { appSettingsAtom, notify } from '../../store/app';
import type {
  AppSettings,
  CompiledProfilePreview,
  DeepLinkImportPayload,
  DownloadProxyMode,
  ProfileMeta,
  ProfileProgressEvent,
  ProfileSourceKind,
} from '../../types/ipc';
import { Button, Modal, Switch } from '../shared';
import styles from './ProfilesPage.module.css';

interface SubModalState {
  mode: 'create' | 'edit';
  sourceKind: ProfileSourceKind;
  profileId?: string;
  name: string;
  url: string;
  headersText: string;
  proxyMode: DownloadProxyMode;
  customProxyUrl: string;
  activate: boolean;
  autoUpdate: boolean;
  updateIntervalHours: string;
}

interface OverridesModalState {
  prependRulesText: string;
  appendRulesText: string;
  tunStack: string;
  customYaml: string;
}

interface ImportModalState {
  name: string;
  filePath: string;
  activate: boolean;
}

interface YamlModalState {
  profile: ProfileMeta;
  content: string;
  loading: boolean;
  saving: boolean;
  validating: boolean;
}

interface PreviewModalState {
  profile: ProfileMeta;
  loading: boolean;
  data: CompiledProfilePreview | null;
}

export function ProfilesPage() {
  const { t, lang } = useI18n();
  const [appSettings, setAppSettings] = useAtom(appSettingsAtom);
  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [progress, setProgress] = useState<ProfileProgressEvent | null>(null);
  const [subModal, setSubModal] = useState<SubModalState | null>(null);
  const [importModal, setImportModal] = useState<ImportModalState | null>(null);
  const [yamlModal, setYamlModal] = useState<YamlModalState | null>(null);
  const [previewModal, setPreviewModal] = useState<PreviewModalState | null>(null);
  const [overridesModal, setOverridesModal] = useState<OverridesModalState | null>(null);
  const [savingOverrides, setSavingOverrides] = useState(false);
  const [updatingAll, setUpdatingAll] = useState(false);
  const [dragOver, setDragOver] = useState(false);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const profilesCountRef = useRef(0);

  useEffect(() => {
    profilesCountRef.current = profiles.length;
  }, [profiles.length]);

  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);

  const loadProfiles = useCallback(async () => {
    try {
      const list = await tauriApi.listProfiles();
      setProfiles(list);
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    let cancelled = false;
    void tauriApi
      .listProfiles()
      .then((list) => {
        if (!cancelled) setProfiles(list);
      })
      .catch((err) => {
        if (!cancelled) notify(String(err), 'error');
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    let unlisten: (() => void) | undefined;
    let clearTimer: number | undefined;

    void tauriApi
      .onProfileProgress((ev) => {
        setProgress(ev);
        if (clearTimer) window.clearTimeout(clearTimer);
        if (ev.stage === 'done') {
          clearTimer = window.setTimeout(() => setProgress(null), 2500);
        }
      })
      .then((fn) => {
        unlisten = fn;
      });

    return () => {
      if (clearTimer) window.clearTimeout(clearTimer);
      unlisten?.();
    };
  }, []);

  useEffect(() => {
    let active = true;
    let unlisten: (() => void) | undefined;
    void tauriApi
      .onProfilesUpdated(() => {
        if (active) void loadProfiles();
      })
      .then((fn) => {
        if (!active) fn();
        else unlisten = fn;
      })
      .catch(() => {});

    const onRefresh = () => {
      void loadProfiles();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => {
      active = false;
      unlisten?.();
      window.removeEventListener('calibox:refresh', onRefresh);
    };
  }, [loadProfiles]);

  useEffect(() => {
    const onDeepLink = (ev: Event) => {
      const detail = (ev as CustomEvent<DeepLinkImportPayload>).detail;
      if (!detail?.url) return;
      setSubModal({
        mode: 'create',
        sourceKind: 'subscription',
        name: detail.name ?? '',
        url: detail.url,
        headersText: 'User-Agent: clash.meta',
        proxyMode: 'direct',
        customProxyUrl: '',
        activate: profilesCountRef.current === 0,
        autoUpdate: false,
        updateIntervalHours: '24',
      });
    };
    window.addEventListener('calibox:deep-link-profile', onDeepLink);
    return () => window.removeEventListener('calibox:deep-link-profile', onDeepLink);
  }, []);

  useEffect(() => {
    let active = true;
    let unlisten: (() => void) | undefined;
    void getCurrentWebview()
      .onDragDropEvent((event) => {
        if (!active) return;
        if (event.payload.type === 'enter' || event.payload.type === 'over') {
          setDragOver(true);
          return;
        }
        if (event.payload.type === 'leave') {
          setDragOver(false);
          return;
        }
        if (event.payload.type === 'drop') {
          setDragOver(false);
          const yamlPath = event.payload.paths.find((p) => /\.ya?ml$/i.test(p));
          if (yamlPath) {
            setImportModal({
              name: basenameWithoutExt(yamlPath),
              filePath: yamlPath,
              activate: profilesCountRef.current === 0,
            });
          }
        }
      })
      .then((fn) => {
        if (!active) fn();
        else unlisten = fn;
      })
      .catch(() => {});
    return () => {
      active = false;
      unlisten?.();
    };
  }, []);

  const hasModalOpen = Boolean(
    subModal || importModal || yamlModal || overridesModal || previewModal
  );

  useEffect(() => {
    if (!hasModalOpen) return;
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.key !== 'Escape') return;
      if (previewModal) {
        setPreviewModal(null);
      } else if (overridesModal) {
        setOverridesModal(null);
      } else if (yamlModal) {
        setYamlModal(null);
      } else if (importModal) {
        setImportModal(null);
      } else if (subModal) {
        setSubModal(null);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [hasModalOpen, previewModal, overridesModal, yamlModal, importModal, subModal]);

  const handleOpenCreateSub = () => {
    setSubModal({
      mode: 'create',
      sourceKind: 'subscription',
      name: '',
      url: '',
      headersText: 'User-Agent: clash.meta',
      proxyMode: 'direct',
      customProxyUrl: '',
      activate: profiles.length === 0,
      autoUpdate: false,
      updateIntervalHours: '24',
    });
  };

  const handleOpenEditMeta = (p: ProfileMeta) => {
    setSubModal({
      mode: 'edit',
      sourceKind: p.source,
      profileId: p.id,
      name: p.name,
      url: p.url ?? '',
      headersText: formatHeadersText(p.headers),
      proxyMode: p.downloadProxy.mode,
      customProxyUrl: p.downloadProxy.customUrl ?? '',
      activate: p.active,
      autoUpdate: Boolean(p.autoUpdate),
      updateIntervalHours:
        p.updateIntervalHours != null && p.updateIntervalHours > 0
          ? String(p.updateIntervalHours)
          : '',
    });
  };

  const handlePasteUrl = async () => {
    try {
      const clip = (await navigator.clipboard.readText()).trim();
      if (!clip) {
        notify(tr('Clipboard is empty', '剪贴板为空'), 'info');
        return;
      }
      setSubModal((prev) => (prev ? { ...prev, url: clip } : prev));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleSaveSubModal = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!subModal) return;
    const name = subModal.name.trim();
    const url = subModal.url.trim();
    if (!name) {
      notify(tr('Profile name is required', '请输入配置名称'), 'error');
      return;
    }
    if (subModal.sourceKind === 'subscription' && !url) {
      notify(tr('Subscription URL is required', '请输入订阅链接'), 'error');
      return;
    }

    const headers = parseHeadersText(subModal.headersText);
    const downloadProxy = {
      mode: subModal.proxyMode,
      customUrl:
        subModal.proxyMode === 'custom' ? subModal.customProxyUrl.trim() || null : null,
    };
    const parsedHours = Number.parseInt(subModal.updateIntervalHours.trim(), 10);
    const updateIntervalHours =
      Number.isFinite(parsedHours) && parsedHours > 0 ? parsedHours : null;

    try {
      setBusyId(subModal.profileId ?? '__create__');
      if (subModal.mode === 'create') {
        await tauriApi.createSubscriptionProfile({
          name,
          url,
          headers,
          downloadProxy,
          activate: subModal.activate,
          autoUpdate: subModal.autoUpdate,
          updateIntervalHours,
        });
        notify(tr('Subscription profile created', '订阅配置已创建'), 'success');
      } else if (subModal.profileId) {
        if (subModal.sourceKind === 'local') {
          await tauriApi.updateProfile({
            id: subModal.profileId,
            name,
          });
        } else {
          await tauriApi.updateProfile({
            id: subModal.profileId,
            name,
            url: url || null,
            headers,
            downloadProxy,
            autoUpdate: subModal.autoUpdate,
            updateIntervalHours,
          });
        }
        notify(tr('Profile updated', '配置已更新'), 'success');
      }
      setSubModal(null);
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handlePickLocalFile = async () => {
    try {
      const selected = await openDialog({
        multiple: false,
        filters: [{ name: 'YAML', extensions: ['yaml', 'yml'] }],
      });
      if (!selected || Array.isArray(selected)) return;
      setImportModal({
        name: basenameWithoutExt(selected),
        filePath: selected,
        activate: profiles.length === 0,
      });
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleConfirmImport = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!importModal) return;
    const name = importModal.name.trim();
    if (!name) {
      notify(tr('Profile name is required', '请输入配置名称'), 'error');
      return;
    }
    try {
      setBusyId('__import__');
      await tauriApi.importLocalProfile({
        name,
        filePath: importModal.filePath,
        activate: importModal.activate,
      });
      setImportModal(null);
      notify(tr('Local profile imported', '本地配置已导入'), 'success');
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleRefresh = async (p: ProfileMeta) => {
    try {
      setBusyId(p.id);
      await tauriApi.refreshProfileSubscription(p.id);
      notify(tr('Subscription refreshed', '订阅已更新'), 'success');
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleUpdateAll = async () => {
    const subs = profiles.filter((p) => p.source === 'subscription');
    if (subs.length === 0) {
      notify(tr('No subscription profiles to update', '没有可更新的订阅配置'), 'info');
      return;
    }
    setUpdatingAll(true);
    let updatedCount = 0;
    let failedCount = 0;
    try {
      for (const p of subs) {
        setBusyId(p.id);
        try {
          await tauriApi.refreshProfileSubscription(p.id);
          updatedCount++;
        } catch {
          failedCount++;
        }
      }
      await loadProfiles();
      if (failedCount > 0) {
        notify(
          tr(
            `Updated ${updatedCount} subscription(s), ${failedCount} failed`,
            `已更新 ${updatedCount} 个订阅，${failedCount} 个失败`
          ),
          'error'
        );
      } else {
        notify(
          tr(
            `Updated ${updatedCount} subscription(s)`,
            `已更新 ${updatedCount} 个订阅`
          ),
          'success'
        );
      }
    } finally {
      setBusyId(null);
      setUpdatingAll(false);
    }
  };

  const handleDuplicate = async (p: ProfileMeta) => {
    try {
      setBusyId(p.id);
      await tauriApi.duplicateProfile(p.id);
      notify(tr('Profile duplicated', '配置已复制'), 'success');
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleExport = async (p: ProfileMeta) => {
    try {
      const destPath = await save({
        defaultPath: `${p.name}.yaml`,
        filters: [{ name: 'YAML', extensions: ['yaml', 'yml'] }],
      });
      if (!destPath) return;
      setBusyId(p.id);
      await tauriApi.exportProfileYaml(p.id, destPath);
      notify(tr('Profile exported', '配置已导出'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleOpenOverrides = () => {
    const overrides = appSettings.configOverrides;
    setOverridesModal({
      prependRulesText: (overrides?.prependRules ?? []).join('\n'),
      appendRulesText: (overrides?.appendRules ?? []).join('\n'),
      tunStack: overrides?.tunStack ?? '',
      customYaml: overrides?.customYaml ?? '',
    });
  };

  const handleSaveOverrides = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!overridesModal) return;
    const nextSettings: AppSettings = {
      ...appSettings,
      configOverrides: {
        ...appSettings.configOverrides,
        prependRules: parseLinesList(overridesModal.prependRulesText),
        appendRules: parseLinesList(overridesModal.appendRulesText),
        tunStack: overridesModal.tunStack.trim() || null,
        customYaml: overridesModal.customYaml.trim() ? overridesModal.customYaml : null,
      },
    };
    setSavingOverrides(true);
    try {
      const saved = await tauriApi.updateAppSettings(nextSettings);
      setAppSettings(saved);
      setOverridesModal(null);
      notify(tr('Global overrides saved', '全局覆写已保存'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setSavingOverrides(false);
    }
  };

  const handleActivate = async (p: ProfileMeta) => {
    try {
      setBusyId(p.id);
      await tauriApi.activateProfile(p.id);
      notify(tr('Profile activated', '配置已启用'), 'success');
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleDelete = async (id: string) => {
    try {
      setBusyId(id);
      await tauriApi.deleteProfile(id);
      setConfirmDeleteId(null);
      notify(tr('Profile deleted', '配置已删除'), 'success');
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setBusyId(null);
    }
  };

  const handleOpenYaml = async (p: ProfileMeta) => {
    setYamlModal({
      profile: p,
      content: '',
      loading: true,
      saving: false,
      validating: false,
    });
    try {
      const yaml = await tauriApi.readProfileYaml(p.id);
      setYamlModal((prev) => (prev ? { ...prev, content: yaml, loading: false } : null));
    } catch (err) {
      notify(String(err), 'error');
      setYamlModal(null);
    }
  };

  const handleValidateYaml = async () => {
    if (!yamlModal) return;
    try {
      setYamlModal((prev) => (prev ? { ...prev, validating: true } : null));
      await tauriApi.validateProfileYaml(yamlModal.content);
      notify(tr('YAML syntax & Mihomo config valid', 'YAML 校验通过'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setYamlModal((prev) => (prev ? { ...prev, validating: false } : null));
    }
  };

  const handleSaveYaml = async () => {
    if (!yamlModal) return;
    try {
      setYamlModal((prev) => (prev ? { ...prev, saving: true } : null));
      await tauriApi.writeProfileYaml(yamlModal.profile.id, yamlModal.content);
      notify(tr('Profile YAML saved', 'YAML 已保存'), 'success');
      setYamlModal(null);
      await loadProfiles();
    } catch (err) {
      notify(String(err), 'error');
      setYamlModal((prev) => (prev ? { ...prev, saving: false } : null));
    }
  };

  const handleOpenPreview = async (p: ProfileMeta) => {
    setPreviewModal({ profile: p, loading: true, data: null });
    try {
      const data = await tauriApi.previewCompiledProfile(p.id);
      setPreviewModal((prev) =>
        prev && prev.profile.id === p.id ? { ...prev, loading: false, data } : prev
      );
    } catch (err) {
      notify(String(err), 'error');
      setPreviewModal(null);
    }
  };

  const handleCopyCompiledYaml = async () => {
    if (!previewModal?.data) return;
    try {
      await navigator.clipboard.writeText(previewModal.data.yaml);
      notify(
        t('profiles.copiedYaml', tr('Compiled YAML copied', '已复制编译后的 YAML')),
        'success'
      );
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleExportCompiledYaml = async () => {
    if (!previewModal?.data) return;
    try {
      const destPath = await save({
        defaultPath: `${previewModal.profile.name}-compiled.yaml`,
        filters: [{ name: 'YAML', extensions: ['yaml', 'yml'] }],
      });
      if (!destPath) return;
      await tauriApi.exportTextFile(destPath, previewModal.data.yaml);
      notify(
        t('profiles.exportedCompiled', tr('Compiled YAML exported', '已导出编译后的 YAML')),
        'success'
      );
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const stageLabel = (stage: ProfileProgressEvent['stage']) => {
    const map: Record<ProfileProgressEvent['stage'], [string, string]> = {
      connecting: ['Connecting...', '正在连接...'],
      downloading: ['Downloading...', '正在下载...'],
      validating: ['Validating YAML...', '正在校验配置...'],
      compiling: ['Compiling defaults...', '正在编译配置...'],
      reloading: ['Reloading core...', '正在重载内核...'],
      done: ['Completed', '完成'],
      error: ['Failed', '失败'],
    };
    const entry = map[stage];
    return entry ? tr(entry[0], entry[1]) : stage;
  };

  return (
    <div className={styles.page}>
      {dragOver && (
        <div className={styles.dropOverlay}>
          <FileUp size={32} />
          <span>{t('profiles.dropHint', 'Drop YAML file to import profile')}</span>
        </div>
      )}

      <div className={styles.header}>
        <div className={styles.titleGroup}>
          <h2 className={styles.title}>{t('profiles.title', tr('Profiles', '配置文件'))}</h2>
          <p className={styles.subtitle}>
            {t(
              'profiles.subtitle',
              tr(
                'Manage subscriptions and local YAML profiles with validation.',
                '管理远程订阅与本地 YAML 配置（保存前自动校验）。'
              )
            )}
          </p>
        </div>
        <div className={styles.actions}>
          <button
            type="button"
            className={styles.btn}
            onClick={() => void handleUpdateAll()}
            disabled={
              busyId !== null ||
              updatingAll ||
              !profiles.some((p) => p.source === 'subscription')
            }
          >
            <RefreshCw size={15} />
            {updatingAll ? tr('Updating All...', '更新中...') : tr('Update All', '全部更新')}
          </button>
          <button
            type="button"
            className={styles.btn}
            onClick={handleOpenOverrides}
            disabled={busyId !== null || updatingAll}
          >
            <Sliders size={15} />
            {tr('Global Overrides', '全局覆写')}
          </button>
          <button
            type="button"
            className={styles.btn}
            onClick={handlePickLocalFile}
            disabled={busyId !== null || updatingAll}
          >
            <FileUp size={15} />
            {t('profiles.importLocal', tr('Import Local YAML', '导入本地 YAML'))}
          </button>
          <button
            type="button"
            className={`${styles.btn} ${styles.btnPrimary}`}
            onClick={handleOpenCreateSub}
            disabled={busyId !== null || updatingAll}
          >
            <Plus size={15} />
            {t('profiles.createSub', tr('New Subscription', '新建订阅'))}
          </button>
        </div>
      </div>

      {progress && (
        <div className={styles.progressCard}>
          <div className={styles.progressTop}>
            <strong>{stageLabel(progress.stage)}</strong>
            <div className={styles.progressRight}>
              <span className="tabular">
                {progress.totalBytes
                  ? `${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}`
                  : progress.downloadedBytes > 0
                    ? formatBytes(progress.downloadedBytes)
                    : `${getProgressPercent(progress)}%`}
              </span>
              <button
                type="button"
                className={`${styles.btn} ${styles.btnSm} ${styles.progressDismiss}`}
                aria-label={t('profiles.dismiss', tr('Dismiss', '关闭'))}
                title={t('profiles.dismiss', tr('Dismiss', '关闭'))}
                onClick={() => setProgress(null)}
              >
                <X size={13} />
              </button>
            </div>
          </div>
          <div className={styles.progressTrack}>
            <div
              className={`${styles.progressFill} ${
                progress.stage === 'error' ? styles.progressFillError : ''
              }`}
              style={{ width: `${getProgressPercent(progress)}%` }}
            />
          </div>
          {progress.message && <span className={styles.subtitle}>{progress.message}</span>}
        </div>
      )}

      {loading ? (
        <div className={styles.empty}>{tr('Loading profiles...', '正在加载配置...')}</div>
      ) : profiles.length === 0 ? (
        <div className={styles.empty}>
          <Download size={28} />
          <div>{tr('No profiles yet. Create a subscription or import a YAML file.', '暂无配置文件，请新建订阅或导入本地 YAML。')}</div>
        </div>
      ) : (
        <div className={styles.grid}>
          {profiles.map((p) => {
            const isBusy = updatingAll || busyId === p.id;
            return (
              <div
                key={p.id}
                className={`${styles.card} ${p.active ? styles.cardActive : ''}`}
              >
                <div className={styles.cardHeader}>
                  <div className={styles.cardTitleRow}>
                    <h3 className={styles.cardName}>{p.name}</h3>
                    {p.active && (
                      <span className={`${styles.badge} ${styles.badgeActive}`}>
                        <CheckCircle2 size={12} />
                        {tr('Active', '当前使用')}
                      </span>
                    )}
                    <span className={styles.badge}>
                      {p.source === 'subscription'
                        ? tr('Subscription', '订阅')
                        : tr('Local', '本地')}
                    </span>
                  </div>
                </div>

                <div className={styles.metaList}>
                  <div>
                    {tr('Size', '大小')}: <span className="tabular">{formatBytes(p.byteSize)}</span>
                    {' · '}
                    {tr('Updated', '更新')}: {formatTimestamp(p.updatedAt, lang)}
                  </div>
                  {p.url && (
                    <div className={styles.urlText} title={p.url}>
                      {p.url}
                    </div>
                  )}
                  {p.source === 'subscription' && (
                    <div>
                      {tr('Download Proxy', '下载代理')}: {p.downloadProxy.mode}
                      {p.updateIntervalHours != null && p.updateIntervalHours > 0 && (
                        <>
                          {' · '}
                          {t('profiles.updateInterval', tr('Update', '更新周期'))}:{' '}
                          {tr(`Every ${p.updateIntervalHours}h`, `每 ${p.updateIntervalHours}h`)}
                        </>
                      )}
                    </div>
                  )}
                  {p.source === 'subscription' &&
                    p.subscriptionInfo &&
                    (() => {
                      const sub = p.subscriptionInfo;
                      const used = (sub.upload ?? 0) + (sub.download ?? 0);
                      const total = sub.total ?? 0;
                      const hasTotal = total > 0;
                      const pct = hasTotal ? Math.min(100, (used / total) * 100) : 0;
                      const expireMs = sub.expire && sub.expire > 0 ? sub.expire * 1000 : null;
                      const isExpired = expireMs !== null && expireMs < Date.now();
                      const expireStr = expireMs
                        ? new Date(expireMs).toLocaleDateString(lang === 'zh' ? 'zh-CN' : 'en-US')
                        : null;
                      return (
                        <div className={styles.quotaBox}>
                          <div className={styles.quotaRow}>
                            <span>
                              {t('profiles.quota', tr('Quota', '流量'))}:{' '}
                              <span className="tabular">
                                {hasTotal
                                  ? `${formatBytes(used)} / ${formatBytes(total)}`
                                  : `${t('profiles.used', tr('Used', '已用'))} ${formatBytes(used)} · ${t('profiles.unlimited', tr('Unlimited', '不限流量'))}`}
                              </span>
                            </span>
                            {expireStr && (
                              <span className={isExpired ? styles.expiredText : undefined}>
                                {isExpired
                                  ? `${t('profiles.expired', tr('Expired', '已过期'))} (${expireStr})`
                                  : `${tr('Expires', '到期')} ${expireStr}`}
                              </span>
                            )}
                          </div>
                          {hasTotal && (
                            <div className={styles.quotaTrack}>
                              <div
                                className={`${styles.quotaFill} ${
                                  isExpired ? styles.quotaFillExpired : ''
                                }`}
                                style={{ width: `${pct}%` }}
                              />
                            </div>
                          )}
                        </div>
                      );
                    })()}
                </div>

                <div className={styles.cardActions}>
                  {!p.active && (
                    <button
                      type="button"
                      className={`${styles.btn} ${styles.btnSm} ${styles.btnPrimary}`}
                      onClick={() => void handleActivate(p)}
                      disabled={isBusy}
                    >
                      {tr('Activate', '启用')}
                    </button>
                  )}
                  {p.source === 'subscription' && (
                    <button
                      type="button"
                      className={`${styles.btn} ${styles.btnSm}`}
                      onClick={() => void handleRefresh(p)}
                      disabled={isBusy}
                    >
                      <RefreshCw size={13} />
                      {tr('Refresh', '更新')}
                    </button>
                  )}
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnSm}`}
                    onClick={() => handleOpenEditMeta(p)}
                    disabled={isBusy}
                  >
                    <Pencil size={13} />
                    {tr('Edit', '编辑')}
                  </button>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnSm}`}
                    onClick={() => void handleOpenPreview(p)}
                    disabled={isBusy}
                  >
                    <Eye size={13} />
                    {t('profiles.previewCompiled', tr('Preview', '预览'))}
                  </button>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnSm}`}
                    onClick={() => void handleOpenYaml(p)}
                    disabled={isBusy}
                  >
                    <Code2 size={13} />
                    YAML
                  </button>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnSm}`}
                    onClick={() => void handleDuplicate(p)}
                    disabled={isBusy}
                  >
                    <Copy size={13} />
                    {tr('Duplicate', '复制')}
                  </button>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnSm}`}
                    onClick={() => void handleExport(p)}
                    disabled={isBusy}
                  >
                    <Download size={13} />
                    {tr('Export', '导出')}
                  </button>
                  {confirmDeleteId === p.id ? (
                    <>
                      <button
                        type="button"
                        className={`${styles.btn} ${styles.btnSm} ${styles.btnDanger}`}
                        onClick={() => void handleDelete(p.id)}
                        disabled={isBusy}
                      >
                        {tr('Confirm', '确认删除')}
                      </button>
                      <button
                        type="button"
                        className={`${styles.btn} ${styles.btnSm}`}
                        onClick={() => setConfirmDeleteId(null)}
                      >
                        {tr('Cancel', '取消')}
                      </button>
                    </>
                  ) : (
                    <button
                      type="button"
                      className={`${styles.btn} ${styles.btnSm} ${styles.btnDanger}`}
                      onClick={() => setConfirmDeleteId(p.id)}
                      disabled={isBusy}
                    >
                      <Trash2 size={13} />
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {subModal && (
        <div className={styles.backdrop}>
          <button
            type="button"
            className={styles.backdropBtn}
            aria-label={tr('Close dialog', '关闭弹窗')}
            onClick={() => setSubModal(null)}
          />
          <form className={styles.modal} onSubmit={handleSaveSubModal}>
            <div className={styles.modalHeader}>
              <h3 className={styles.modalTitle}>
                {subModal.mode === 'create'
                  ? tr('Create Subscription Profile', '新建订阅配置')
                  : tr('Edit Profile', '编辑配置')}
              </h3>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setSubModal(null)}
                aria-label="Close"
              >
                <X size={15} />
              </button>
            </div>

            <div className={styles.field}>
              <label className={styles.label}>{tr('Name', '名称')}</label>
              <input
                className={styles.input}
                value={subModal.name}
                onChange={(e) => setSubModal({ ...subModal, name: e.target.value })}
                placeholder="My Subscription"
              />
            </div>

            {subModal.sourceKind === 'subscription' && (
              <>
                <div className={styles.field}>
                  <label className={styles.label}>{tr('Subscription URL', '订阅链接')}</label>
                  <div className={styles.inputRow}>
                    <input
                      className={styles.input}
                      value={subModal.url}
                      onChange={(e) => setSubModal({ ...subModal, url: e.target.value })}
                      placeholder="https://example.com/sub"
                    />
                    <button
                      type="button"
                      className={styles.btn}
                      onClick={() => void handlePasteUrl()}
                    >
                      <ClipboardPaste size={14} />
                      {tr('Paste URL', '粘贴链接')}
                    </button>
                  </div>
                </div>

                <div className={styles.switchRow}>
                  <span className={styles.label}>{tr('Auto-Update', '自动更新')}</span>
                  <Switch
                    checked={subModal.autoUpdate}
                    label={tr('Auto-Update', '自动更新')}
                    onChange={(checked) => setSubModal({ ...subModal, autoUpdate: checked })}
                  />
                </div>

                <div className={styles.field}>
                  <label className={styles.label}>
                    {t('profiles.updateInterval', tr('Update Interval (hours)', '更新周期（小时）'))}
                  </label>
                  <input
                    type="number"
                    min={1}
                    step={1}
                    className={styles.input}
                    value={subModal.updateIntervalHours}
                    onChange={(e) =>
                      setSubModal({ ...subModal, updateIntervalHours: e.target.value })
                    }
                    placeholder="24"
                  />
                </div>

                <div className={styles.field}>
                  <label className={styles.label}>
                    {tr('Custom HTTP Headers (Key: Value per line)', '自定义 HTTP 请求头（每行 Key: Value）')}
                  </label>
                  <textarea
                    className={styles.textarea}
                    rows={3}
                    value={subModal.headersText}
                    onChange={(e) => setSubModal({ ...subModal, headersText: e.target.value })}
                  />
                </div>

                <div className={styles.field}>
                  <label className={styles.label}>{tr('Download Proxy', '下载代理')}</label>
                  <select
                    className={styles.select}
                    value={subModal.proxyMode}
                    onChange={(e) =>
                      setSubModal({
                        ...subModal,
                        proxyMode: e.target.value as DownloadProxyMode,
                      })
                    }
                  >
                    <option value="direct">{tr('Direct (No Proxy)', '直连（不使用代理）')}</option>
                    <option value="mihomo">{tr('Use Active Mihomo Core', '通过当前 Mihomo 内核')}</option>
                    <option value="custom">{tr('Custom Proxy URL', '自定义代理地址')}</option>
                  </select>
                </div>

                {subModal.proxyMode === 'custom' && (
                  <div className={styles.field}>
                    <label className={styles.label}>
                      {tr('Custom Proxy URL (http:// or socks5://)', '自定义代理地址')}
                    </label>
                    <input
                      className={styles.input}
                      value={subModal.customProxyUrl}
                      onChange={(e) =>
                        setSubModal({ ...subModal, customProxyUrl: e.target.value })
                      }
                      placeholder="http://127.0.0.1:7890"
                    />
                  </div>
                )}
              </>
            )}

            {subModal.mode === 'create' && (
              <label className={styles.checkboxRow}>
                <input
                  type="checkbox"
                  checked={subModal.activate}
                  onChange={(e) => setSubModal({ ...subModal, activate: e.target.checked })}
                />
                <span>{tr('Activate immediately after download', '下载后立即启用')}</span>
              </label>
            )}

            <div className={styles.modalFooter}>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setSubModal(null)}
              >
                {tr('Cancel', '取消')}
              </button>
              <button
                type="submit"
                className={`${styles.btn} ${styles.btnPrimary}`}
                disabled={busyId !== null}
              >
                {subModal.mode === 'create' ? tr('Download & Save', '下载并保存') : tr('Save', '保存')}
              </button>
            </div>
          </form>
        </div>
      )}

      {importModal && (
        <div className={styles.backdrop}>
          <button
            type="button"
            className={styles.backdropBtn}
            aria-label={tr('Close dialog', '关闭弹窗')}
            onClick={() => setImportModal(null)}
          />
          <form className={styles.modal} onSubmit={handleConfirmImport}>
            <div className={styles.modalHeader}>
              <h3 className={styles.modalTitle}>
                {tr('Import Local YAML Profile', '导入本地 YAML 配置')}
              </h3>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setImportModal(null)}
              >
                <X size={15} />
              </button>
            </div>

            <div className={styles.field}>
              <label className={styles.label}>{tr('File Path', '文件路径')}</label>
              <input className={styles.input} value={importModal.filePath} readOnly />
            </div>

            <div className={styles.field}>
              <label className={styles.label}>{tr('Profile Name', '配置名称')}</label>
              <input
                className={styles.input}
                value={importModal.name}
                onChange={(e) => setImportModal({ ...importModal, name: e.target.value })}
              />
            </div>

            <label className={styles.checkboxRow}>
              <input
                type="checkbox"
                checked={importModal.activate}
                onChange={(e) =>
                  setImportModal({ ...importModal, activate: e.target.checked })
                }
              />
              <span>{tr('Activate immediately after import', '导入后立即启用')}</span>
            </label>

            <div className={styles.modalFooter}>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setImportModal(null)}
              >
                {tr('Cancel', '取消')}
              </button>
              <button
                type="submit"
                className={`${styles.btn} ${styles.btnPrimary}`}
                disabled={busyId !== null}
              >
                {tr('Import', '导入')}
              </button>
            </div>
          </form>
        </div>
      )}

      {yamlModal && (
        <div className={styles.backdrop}>
          <button
            type="button"
            className={styles.backdropBtn}
            aria-label={tr('Close dialog', '关闭弹窗')}
            onClick={() => setYamlModal(null)}
          />
          <div
            className={`${styles.modal} ${styles.modalWide}`}
            role="dialog"
            aria-modal="true"
          >
            <div className={styles.modalHeader}>
              <h3 className={styles.modalTitle}>
                {yamlModal.profile.name} — YAML
              </h3>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setYamlModal(null)}
              >
                <X size={15} />
              </button>
            </div>

            {yamlModal.loading ? (
              <div className={styles.empty}>{tr('Loading YAML...', '正在加载 YAML...')}</div>
            ) : (
              <textarea
                className={`${styles.textarea} ${styles.yamlEditor}`}
                value={yamlModal.content}
                onChange={(e) =>
                  setYamlModal((prev) =>
                    prev ? { ...prev, content: e.target.value } : null
                  )
                }
                onKeyDown={(e) => {
                  if (e.key !== 'Tab') return;
                  e.preventDefault();
                  const el = e.currentTarget;
                  const start = el.selectionStart;
                  const end = el.selectionEnd;
                  const next = `${yamlModal.content.slice(0, start)}  ${yamlModal.content.slice(end)}`;
                  setYamlModal((prev) => (prev ? { ...prev, content: next } : null));
                  requestAnimationFrame(() => {
                    el.selectionStart = start + 2;
                    el.selectionEnd = start + 2;
                  });
                }}
                spellCheck={false}
              />
            )}

            <div className={styles.modalFooter}>
              <button
                type="button"
                className={styles.btn}
                onClick={() => void handleValidateYaml()}
                disabled={yamlModal.loading || yamlModal.validating || yamlModal.saving}
              >
                {yamlModal.validating
                  ? tr('Validating...', '校验中...')
                  : tr('Validate', '校验配置')}
              </button>
              <button
                type="button"
                className={styles.btn}
                onClick={() => setYamlModal(null)}
              >
                {tr('Close', '关闭')}
              </button>
              <button
                type="button"
                className={`${styles.btn} ${styles.btnPrimary}`}
                onClick={() => void handleSaveYaml()}
                disabled={yamlModal.loading || yamlModal.saving}
              >
                {yamlModal.saving ? tr('Saving...', '保存中...') : tr('Save & Apply', '保存并应用')}
              </button>
            </div>
          </div>
        </div>
      )}

      <Modal
        open={overridesModal !== null}
        title={tr('Global Config Overrides', '全局配置覆写')}
        onClose={() => setOverridesModal(null)}
      >
        {overridesModal && (
          <form className={styles.overridesForm} onSubmit={(e) => void handleSaveOverrides(e)}>
            <div className={styles.field}>
              <label className={styles.label}>
                {tr('Prepend Rules (one per line)', '前置规则（每行一条）')}
              </label>
              <textarea
                className={`${styles.textarea} ${styles.monoTextarea}`}
                rows={4}
                value={overridesModal.prependRulesText}
                onChange={(e) =>
                  setOverridesModal({ ...overridesModal, prependRulesText: e.target.value })
                }
                placeholder="DOMAIN-SUFFIX,openai.com,Proxy"
                spellCheck={false}
              />
            </div>

            <div className={styles.field}>
              <label className={styles.label}>
                {tr('Append Rules (one per line)', '后置规则（每行一条）')}
              </label>
              <textarea
                className={`${styles.textarea} ${styles.monoTextarea}`}
                rows={4}
                value={overridesModal.appendRulesText}
                onChange={(e) =>
                  setOverridesModal({ ...overridesModal, appendRulesText: e.target.value })
                }
                placeholder="DOMAIN-SUFFIX,internal.corp,DIRECT"
                spellCheck={false}
              />
              <span className={styles.hint}>
                {tr(
                  'Inserted automatically before the final MATCH rule.',
                  '会自动插入在最终 MATCH 规则之前。'
                )}
              </span>
            </div>

            <div className={styles.field}>
              <label className={styles.label}>{tr('TUN Stack Override', 'TUN 网络栈覆写')}</label>
              <select
                className={styles.select}
                value={overridesModal.tunStack}
                onChange={(e) =>
                  setOverridesModal({ ...overridesModal, tunStack: e.target.value })
                }
              >
                <option value="">{tr('Default (Profile)', '默认（沿用配置）')}</option>
                <option value="system">system</option>
                <option value="gvisor">gvisor</option>
                <option value="mixed">mixed</option>
              </select>
            </div>

            <div className={styles.field}>
              <label className={styles.label}>
                {tr('Custom YAML Patch (optional)', '自定义 YAML 合并片段（可选）')}
              </label>
              <textarea
                className={`${styles.textarea} ${styles.monoTextarea}`}
                rows={5}
                value={overridesModal.customYaml}
                onChange={(e) =>
                  setOverridesModal({ ...overridesModal, customYaml: e.target.value })
                }
                placeholder={'dns:\n  enable: true'}
                spellCheck={false}
              />
              <span className={styles.hint}>
                {tr(
                  'Optional YAML mapping merged into root config.',
                  '可选 YAML 映射对象，将合并到根配置中。'
                )}
              </span>
            </div>

            <div className={styles.modalFooter}>
              <Button variant="outline" onClick={() => setOverridesModal(null)}>
                {tr('Cancel', '取消')}
              </Button>
              <Button type="submit" variant="primary" disabled={savingOverrides}>
                {savingOverrides ? tr('Saving...', '保存中...') : tr('Save Overrides', '保存覆写')}
              </Button>
            </div>
          </form>
        )}
      </Modal>

      <Modal
        open={previewModal !== null}
        title={
          previewModal
            ? `${previewModal.profile.name} — ${t('profiles.compiledPreview', tr('Compiled Preview', '编译预览'))}`
            : ''
        }
        onClose={() => setPreviewModal(null)}
        footer={
          previewModal?.data ? (
            <>
              <Button variant="outline" onClick={() => void handleCopyCompiledYaml()}>
                <Copy size={14} />
                {t('profiles.copyYaml', tr('Copy YAML', '复制 YAML'))}
              </Button>
              <Button variant="outline" onClick={() => void handleExportCompiledYaml()}>
                <Download size={14} />
                {t('profiles.exportCompiled', tr('Export Compiled YAML', '导出编译后 YAML'))}
              </Button>
              <Button variant="primary" onClick={() => setPreviewModal(null)}>
                {t('common.close', tr('Close', '关闭'))}
              </Button>
            </>
          ) : undefined
        }
      >
        {previewModal?.loading ? (
          <div className={styles.empty}>
            {t('profiles.loadingPreview', tr('Compiling profile preview...', '正在编译预览...'))}
          </div>
        ) : previewModal?.data ? (
          <div className={styles.previewBody}>
            <div className={styles.previewStats}>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>
                  {t('profiles.rulesCount', tr('Rules', '规则数'))}
                </span>
                <span className={`${styles.previewStatValue} tabular`}>
                  {previewModal.data.rulesCount}
                </span>
              </div>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>
                  {t('profiles.proxiesCount', tr('Proxies', '节点数'))}
                </span>
                <span className={`${styles.previewStatValue} tabular`}>
                  {previewModal.data.proxiesCount}
                </span>
              </div>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>
                  {t('profiles.groupsCount', tr('Groups', '策略组'))}
                </span>
                <span className={`${styles.previewStatValue} tabular`}>
                  {previewModal.data.groupsCount}
                </span>
              </div>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>
                  {t('profiles.proxyPort', tr('Proxy Port', '代理端口'))}
                </span>
                <span className={`${styles.previewStatValue} tabular`}>
                  {previewModal.data.proxyPort}
                </span>
              </div>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>TUN</span>
                <span className={styles.previewStatValue}>
                  {previewModal.data.tunEnabled
                    ? tr('Enabled', '已开启')
                    : tr('Disabled', '已关闭')}
                </span>
              </div>
              <div className={styles.previewStat}>
                <span className={styles.previewStatLabel}>
                  {t('profiles.controllerUrl', tr('Controller', '控制器'))}
                </span>
                <span className={styles.previewStatValue} title={previewModal.data.controllerUrl}>
                  {previewModal.data.controllerUrl}
                </span>
              </div>
            </div>

            <textarea
              className={styles.previewYaml}
              value={previewModal.data.yaml}
              readOnly
              spellCheck={false}
              aria-label={t('profiles.compiledYaml', tr('Compiled YAML', '编译后 YAML'))}
            />
          </div>
        ) : null}
      </Modal>
    </div>
  );
}
