import { save } from '@tauri-apps/plugin-dialog';
import {
  CheckCircle2,
  Copy,
  Download,
  Edit3,
  Eye,
  FileCode2,
  MoreHorizontal,
  Plus,
  RefreshCw,
  Trash2,
  Upload,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, EmptyState, Modal } from '~/components/shared';
import { useI18n } from '~/i18n';
import { notify } from '~/store/app';
import type { CompiledProfilePreview, ProfileMeta } from '~/types/ipc';
import {
  formatBytes,
  formatExpireDate,
  formatProfileSource,
  formatRelativeUpdate,
  quotaBarColor,
} from '~/utils/format';

function formatProgressStage(stage: string, isZh: boolean): string {
  if (!isZh) return `${stage}...`;
  switch (stage) {
    case 'downloading':
      return '正在下载订阅…';
    case 'downloaded':
      return '下载完成，准备处理…';
    case 'converting':
      return '正在转换配置格式…';
    case 'validating':
      return '正在校验配置有效性…';
    case 'reloading':
      return '正在应用新配置…';
    default:
      return '正在处理…';
  }
}

export function ProfilesPage() {
  const { isZh } = useI18n();
  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [progressMsg, setProgressMsg] = useState<string | null>(null);
  const [updatingId, setUpdatingId] = useState<string | null>(null);
  const [openMenuId, setOpenMenuId] = useState<string | null>(null);
  const [deleteConfirmTarget, setDeleteConfirmTarget] = useState<ProfileMeta | null>(null);

  const [subModalOpen, setSubModalOpen] = useState(false);
  const [subName, setSubName] = useState('');
  const [subUrl, setSubUrl] = useState('');
  const [subProxyMode, setSubProxyMode] = useState<'direct' | 'core'>('direct');
  const [subInterval, setSubInterval] = useState('24');

  const [importing, setImporting] = useState(false);
  const [importModalOpen, setImportModalOpen] = useState(false);
  const [impName, setImpName] = useState('');
  const [impContent, setImpContent] = useState('');

  const [editorTarget, setEditorTarget] = useState<ProfileMeta | null>(null);
  const [editorYaml, setEditorYaml] = useState('');
  const [previewData, setPreviewData] = useState<CompiledProfilePreview | null>(null);

  const load = useCallback(async () => {
    try {
      const list = await tauriApi.listProfiles();
      setProfiles(list ?? []);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, []);

  useEffect(() => {
    void load();
    let disposed = false;
    const unsubs: Array<() => void> = [];
    void tauriApi
      .onProfileProgress((ev) => {
        if (ev.stage === 'done' || ev.stage === 'error') setProgressMsg(null);
        else setProgressMsg(formatProgressStage(ev.stage, isZh));
      })
      .then((u) => {
        if (disposed) u();
        else unsubs.push(u);
      })
      .catch(() => {});
    void tauriApi
      .onProfilesUpdated(() => void load())
      .then((u) => {
        if (disposed) u();
        else unsubs.push(u);
      })
      .catch(() => {});

    const onRefresh = () => void load();
    window.addEventListener('calibox:refresh', onRefresh);
    return () => {
      disposed = true;
      for (const u of unsubs) u();
      window.removeEventListener('calibox:refresh', onRefresh);
    };
  }, [isZh, load]);

  useEffect(() => {
    if (!openMenuId) return;
    const close = () => setOpenMenuId(null);
    document.addEventListener('click', close);
    return () => document.removeEventListener('click', close);
  }, [openMenuId]);

  const handleCreateSub = async () => {
    if (importing) return;
    setImporting(true);
    try {
      await tauriApi.createSubscriptionProfile({
        name: subName.trim() || (isZh ? '新订阅' : 'Subscription'),
        url: subUrl.trim(),
        downloadProxy: { mode: subProxyMode },
        updateIntervalHours: Number.parseInt(subInterval, 10) || 24,
        autoUpdate: true,
        activate: profiles.length === 0,
      });
      setSubModalOpen(false);
      setSubName('');
      setSubUrl('');
      await load();
      window.dispatchEvent(new CustomEvent('calibox:refresh'));
      notify(isZh ? '订阅已添加' : 'Subscription added', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setImporting(false);
    }
  };

  const handleImportLocal = async () => {
    if (importing) return;
    setImporting(true);
    try {
      await tauriApi.importLocalProfile({
        name: impName.trim() || (isZh ? '本地配置' : 'Local Profile'),
        content: impContent,
        activate: profiles.length === 0,
      });
      setImportModalOpen(false);
      setImpName('');
      setImpContent('');
      await load();
      window.dispatchEvent(new CustomEvent('calibox:refresh'));
      notify(isZh ? '配置已导入' : 'Profile imported', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setImporting(false);
    }
  };

  const handleOpenEditor = async (p: ProfileMeta) => {
    try {
      const yaml = await tauriApi.readProfileYaml(p.id);
      setEditorTarget(p);
      setEditorYaml(yaml);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleSaveEditor = async () => {
    if (!editorTarget) return;
    try {
      await tauriApi.writeProfileYaml(editorTarget.id, editorYaml);
      setEditorTarget(null);
      await load();
      notify(isZh ? '已保存并通过校验' : 'Saved and validated', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handlePreview = async (id: string) => {
    try {
      setPreviewData(await tauriApi.previewCompiledProfile(id));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleExport = async (p: ProfileMeta) => {
    try {
      const dest = await save({ defaultPath: `${p.name}.yaml` });
      if (!dest) return;
      await tauriApi.exportProfileYaml(p.id, dest);
      notify(isZh ? '配置已导出' : 'Profile exported', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleConfirmDelete = async () => {
    if (!deleteConfirmTarget) return;
    try {
      await tauriApi.deleteProfile(deleteConfirmTarget.id);
      setDeleteConfirmTarget(null);
      await load();
      window.dispatchEvent(new CustomEvent('calibox:refresh'));
      notify(isZh ? '配置已删除' : 'Profile deleted', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
          <Button variant="primary" onClick={() => setSubModalOpen(true)}>
            <Plus size={14} />
            {isZh ? '添加订阅' : 'Add Subscription'}
          </Button>
          <Button variant="outline" onClick={() => setImportModalOpen(true)}>
            <Upload size={14} />
            {isZh ? '导入本地配置' : 'Import Local File'}
          </Button>
          {progressMsg && <Badge>{progressMsg}</Badge>}
        </div>
        <Button size="sm" variant="outline" onClick={() => void load()}>
          <RefreshCw size={13} />
          {isZh ? '刷新' : 'Refresh'}
        </Button>
      </div>

      {profiles.length === 0 ? (
        <Card>
          <EmptyState
            icon={<FileCode2 size={30} />}
            title={isZh ? '暂无配置文件' : 'No profiles yet'}
            hint={
              isZh
                ? '添加远程订阅链接或导入本地文件后即可使用；第三方客户端格式将在导入时自动转换。'
                : 'Add a subscription URL or import a local profile; third-party formats are converted automatically.'
            }
          />
        </Card>
      ) : (
        <div
          style={{
            display: 'grid',
            gridTemplateColumns: 'repeat(auto-fill, minmax(300px, 1fr))',
            gap: 12,
          }}
        >
          {profiles.map((p) => {
            const sub = p.subscriptionInfo;
            const used = sub ? sub.upload + sub.download : 0;
            const pct = sub && sub.total > 0 ? Math.min(100, (used / sub.total) * 100) : 0;
            const barColor = quotaBarColor(pct);
            const isMenuOpen = openMenuId === p.id;

            return (
              <Card
                key={p.id}
                style={{
                  borderColor: p.active ? 'var(--accent)' : undefined,
                  display: 'flex',
                  flexDirection: 'column',
                  justifyContent: 'space-between',
                }}
              >
                <div>
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'flex-start',
                      gap: 8,
                    }}
                  >
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                        <strong
                          title={p.name}
                          style={{
                            fontSize: 15,
                            lineHeight: 1.35,
                            wordBreak: 'break-word',
                          }}
                        >
                          {p.name}
                        </strong>
                        {p.active && <Badge tone="success">{isZh ? '使用中' : 'Active'}</Badge>}
                        <Badge>{formatProfileSource(p.source, isZh)}</Badge>
                      </div>
                      <div
                        className="tabular"
                        style={{ fontSize: 12, color: 'var(--text-muted)', marginTop: 4 }}
                      >
                        <span className="nowrap">{formatBytes(p.byteSize)}</span>
                        {' · '}
                        <span className="nowrap">{formatRelativeUpdate(p.updatedAt, isZh)}</span>
                      </div>
                    </div>
                  </div>

                  {sub && sub.total > 0 && (
                    <div style={{ margin: '12px 0 4px' }}>
                      <div
                        className="tabular"
                        style={{
                          display: 'flex',
                          justifyContent: 'space-between',
                          gap: 8,
                          fontSize: 12,
                          color: pct > 95 ? 'var(--danger)' : pct > 80 ? 'var(--warning)' : 'var(--text-muted)',
                          marginBottom: 5,
                        }}
                      >
                        <span className="nowrap">
                          {formatBytes(used)} / {formatBytes(sub.total)} ({pct.toFixed(0)}%)
                        </span>
                        {sub.expire ? (
                          <span className="nowrap" style={{ color: 'var(--text-muted)' }}>
                            {formatExpireDate(sub.expire, isZh)}
                          </span>
                        ) : null}
                      </div>
                      <div className="progress-track">
                        <div
                          className="progress-fill"
                          style={{ width: `${pct}%`, background: barColor }}
                        />
                      </div>
                    </div>
                  )}
                </div>

                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    gap: 8,
                    marginTop: 14,
                    paddingTop: 10,
                    borderTop: '1px solid color-mix(in srgb, var(--border) 55%, transparent)',
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                    {!p.active && (
                      <Button
                        size="sm"
                        variant="outline"
                        onClick={async () => {
                          try {
                            await tauriApi.activateProfile(p.id);
                            await load();
                            window.dispatchEvent(new CustomEvent('calibox:refresh'));
                            notify(isZh ? '已切换至该配置' : 'Profile activated', 'success');
                          } catch (err) {
                            notify(err instanceof Error ? err.message : String(err), 'error');
                          }
                        }}
                      >
                        <CheckCircle2 size={13} />
                        {isZh ? '使用' : 'Use'}
                      </Button>
                    )}
                    {p.source === 'subscription' && (
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={updatingId === p.id}
                        onClick={async () => {
                          setUpdatingId(p.id);
                          try {
                            await tauriApi.refreshProfileSubscription(p.id);
                            await load();
                            notify(isZh ? '订阅已更新' : 'Subscription updated', 'success');
                          } catch (err) {
                            notify(err instanceof Error ? err.message : String(err), 'error');
                          } finally {
                            setUpdatingId(null);
                          }
                        }}
                      >
                        <RefreshCw size={12} />
                        {updatingId === p.id
                          ? isZh
                            ? '更新中…'
                            : 'Updating...'
                          : isZh
                            ? '更新'
                            : 'Update'}
                      </Button>
                    )}
                  </div>

                  <div style={{ position: 'relative' }} onClick={(e) => e.stopPropagation()}>
                    <Button
                      size="sm"
                      variant="ghost"
                      title={isZh ? '更多操作' : 'More actions'}
                      aria-label={isZh ? `${p.name} 的更多操作` : `More actions for ${p.name}`}
                      aria-expanded={isMenuOpen}
                      aria-haspopup="menu"
                      onClick={() => setOpenMenuId((cur) => (cur === p.id ? null : p.id))}
                    >
                      <MoreHorizontal size={15} />
                      <span>{isZh ? '更多' : 'More'}</span>
                    </Button>

                    {isMenuOpen && (
                      <div className="m-menu-popover" role="menu">
                        <button
                          type="button"
                          role="menuitem"
                          className="m-menu-item"
                          onClick={() => {
                            setOpenMenuId(null);
                            void handleOpenEditor(p);
                          }}
                        >
                          <Edit3 size={13} />
                          <span>{isZh ? '编辑配置内容' : 'Edit Configuration'}</span>
                        </button>
                        <button
                          type="button"
                          role="menuitem"
                          className="m-menu-item"
                          onClick={() => {
                            setOpenMenuId(null);
                            void handlePreview(p.id);
                          }}
                        >
                          <Eye size={13} />
                          <span>{isZh ? '预览生效配置' : 'Preview Compiled'}</span>
                        </button>
                        <button
                          type="button"
                          role="menuitem"
                          className="m-menu-item"
                          onClick={async () => {
                            setOpenMenuId(null);
                            await tauriApi.duplicateProfile(p.id);
                            await load();
                            notify(isZh ? '已创建配置副本' : 'Profile duplicated', 'success');
                          }}
                        >
                          <Copy size={13} />
                          <span>{isZh ? '创建副本' : 'Duplicate'}</span>
                        </button>
                        <button
                          type="button"
                          role="menuitem"
                          className="m-menu-item"
                          onClick={() => {
                            setOpenMenuId(null);
                            void handleExport(p);
                          }}
                        >
                          <Download size={13} />
                          <span>{isZh ? '导出到文件' : 'Export File'}</span>
                        </button>
                        <div className="m-menu-divider" />
                        <button
                          type="button"
                          role="menuitem"
                          className="m-menu-item danger"
                          onClick={() => {
                            setOpenMenuId(null);
                            setDeleteConfirmTarget(p);
                          }}
                        >
                          <Trash2 size={13} />
                          <span>{isZh ? '删除配置' : 'Delete Profile'}</span>
                        </button>
                      </div>
                    )}
                  </div>
                </div>
              </Card>
            );
          })}
        </div>
      )}

      {deleteConfirmTarget && (
        <Modal
          title={isZh ? '确认删除配置' : 'Delete Profile'}
          onClose={() => setDeleteConfirmTarget(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setDeleteConfirmTarget(null)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="danger" onClick={() => void handleConfirmDelete()}>
                <Trash2 size={13} />
                {isZh ? '确认删除' : 'Delete'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? `确定要删除配置「${deleteConfirmTarget.name}」吗？删除后本地保存的内容将无法恢复。`
              : `Are you sure you want to delete "${deleteConfirmTarget.name}"? This action cannot be undone.`}
          </p>
        </Modal>
      )}

      {subModalOpen && (
        <Modal
          title={isZh ? '添加订阅配置' : 'Add Subscription'}
          onClose={() => setSubModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setSubModalOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="primary" disabled={importing} onClick={() => void handleCreateSub()}>
                {isZh ? '下载并导入' : 'Download & Import'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              className="m-input"
              placeholder={isZh ? '配置名称' : 'Profile name'}
              value={subName}
              onChange={(e) => setSubName(e.target.value)}
            />
            <input
              className="m-input"
              placeholder="https://..."
              value={subUrl}
              onChange={(e) => setSubUrl(e.target.value)}
            />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <select
                aria-label={isZh ? '下载方式' : 'Download mode'}
                value={subProxyMode}
                onChange={(e) => setSubProxyMode(e.target.value as 'direct' | 'core')}
              >
                <option value="direct">{isZh ? '直接连接下载' : 'Direct Connection'}</option>
                <option value="core">{isZh ? '经当前代理下载' : 'Through Active Proxy'}</option>
              </select>
              <input
                className="m-input"
                type="number"
                min={1}
                placeholder={isZh ? '自动更新间隔（小时）' : 'Update interval (hours)'}
                value={subInterval}
                onChange={(e) => setSubInterval(e.target.value)}
              />
            </div>
          </div>
        </Modal>
      )}

      {importModalOpen && (
        <Modal
          title={isZh ? '导入本地配置' : 'Import Local Profile'}
          wide
          onClose={() => setImportModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setImportModalOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="primary" disabled={importing} onClick={() => void handleImportLocal()}>
                {isZh ? '校验并导入' : 'Validate & Import'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              className="m-input"
              placeholder={isZh ? '配置名称' : 'Profile name'}
              value={impName}
              onChange={(e) => setImpName(e.target.value)}
            />
            <textarea
              className="m-textarea mono"
              style={{ minHeight: 280 }}
              placeholder={
                isZh
                  ? '粘贴配置内容（支持原生格式及主流第三方订阅自动转换）…'
                  : 'Paste YAML or JSON profile content (auto-converts non-native formats)...'
              }
              value={impContent}
              onChange={(e) => setImpContent(e.target.value)}
            />
          </div>
        </Modal>
      )}

      {editorTarget && (
        <Modal
          title={`${isZh ? '编辑配置' : 'Edit Profile'}：${editorTarget.name}`}
          wide
          onClose={() => setEditorTarget(null)}
          footer={
            <>
              <Button
                variant="outline"
                onClick={async () => {
                  try {
                    await tauriApi.validateProfileYaml(editorYaml);
                    notify(isZh ? '配置校验通过' : 'Configuration is valid', 'success');
                  } catch (err) {
                    notify(err instanceof Error ? err.message : String(err), 'error');
                  }
                }}
              >
                {isZh ? '校验语法' : 'Validate'}
              </Button>
              <Button variant="primary" onClick={() => void handleSaveEditor()}>
                {isZh ? '保存并应用' : 'Save & Apply'}
              </Button>
            </>
          }
        >
          <textarea
            className="m-textarea mono"
            style={{ minHeight: 420 }}
            value={editorYaml}
            onChange={(e) => setEditorYaml(e.target.value)}
          />
        </Modal>
      )}

      {previewData && (
        <Modal
          title={isZh ? '最终生效配置预览' : 'Compiled Runtime Configuration'}
          wide
          onClose={() => setPreviewData(null)}
        >
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 10 }}>
            <Badge>
              {isZh ? '节点数' : 'Outbounds'}：{previewData.outboundsCount}
            </Badge>
            <Badge>
              {isZh ? '策略组' : 'Groups'}：{previewData.groupsCount}
            </Badge>
            <Badge>
              {isZh ? '规则数' : 'Rules'}：{previewData.rulesCount}
            </Badge>
            <Badge>
              {isZh ? '代理端口' : 'Port'}：:{previewData.proxyPort}
            </Badge>
            <Badge tone={previewData.tunEnabled ? 'success' : 'default'}>
              {isZh
                ? `虚拟网卡：${previewData.tunEnabled ? '开启' : '关闭'}`
                : `TUN: ${previewData.tunEnabled ? 'On' : 'Off'}`}
            </Badge>
          </div>
          <div className="code-block" style={{ maxHeight: 440 }}>
            {previewData.yaml}
          </div>
        </Modal>
      )}
    </div>
  );
}
