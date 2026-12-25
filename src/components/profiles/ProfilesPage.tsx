import { save } from '@tauri-apps/plugin-dialog';
import {
  CheckCircle2,
  Copy,
  Download,
  Edit3,
  Eye,
  FileCode2,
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
import type { CompiledProfilePreview, DeepLinkImportPayload, ProfileMeta } from '~/types/ipc';
import { formatBytes, formatTimestamp } from '~/utils/format';

export function ProfilesPage() {
  const { isZh } = useI18n();
  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [progressMsg, setProgressMsg] = useState<string | null>(null);

  const [subModalOpen, setSubModalOpen] = useState(false);
  const [subName, setSubName] = useState('');
  const [subUrl, setSubUrl] = useState('');
  const [subProxyMode, setSubProxyMode] = useState<'direct' | 'core'>('direct');
  const [subInterval, setSubInterval] = useState('24');

  const [importModalOpen, setImportModalOpen] = useState(false);
  const [impName, setImpName] = useState('');
  const [impContent, setImpContent] = useState('');

  const [editorTarget, setEditorTarget] = useState<ProfileMeta | null>(null);
  const [editorYaml, setEditorYaml] = useState('');
  const [previewData, setPreviewData] = useState<CompiledProfilePreview | null>(null);

  const load = useCallback(async () => {
    try {
      setProfiles(await tauriApi.listProfiles());
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, []);

  useEffect(() => {
    void load();
    let unlistenProg: (() => void) | undefined;
    let unlistenUpd: (() => void) | undefined;
    void tauriApi.onProfileProgress((ev) => {
      if (ev.stage === 'done') setProgressMsg(null);
      else if (ev.stage === 'error') setProgressMsg(null);
      else setProgressMsg(`${ev.stage}...`);
    }).then((u) => { unlistenProg = u; });
    void tauriApi.onProfilesUpdated(() => void load()).then((u) => { unlistenUpd = u; });

    const deepLinkHandler = (e: Event) => {
      const payload = (e as CustomEvent<DeepLinkImportPayload>).detail;
      setSubName(payload.name || '');
      setSubUrl(payload.url || '');
      setSubModalOpen(true);
    };
    window.addEventListener('calibox:deep-link-profile', deepLinkHandler);
    return () => {
      unlistenProg?.();
      unlistenUpd?.();
      window.removeEventListener('calibox:deep-link-profile', deepLinkHandler);
    };
  }, [load]);

  const handleCreateSub = async () => {
    try {
      await tauriApi.createSubscriptionProfile({
        name: subName.trim() || 'Subscription',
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
      notify(isZh ? '订阅已添加' : 'Subscription added', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleImportLocal = async () => {
    try {
      await tauriApi.importLocalProfile({
        name: impName.trim() || 'Local Profile',
        content: impContent,
        activate: profiles.length === 0,
      });
      setImportModalOpen(false);
      setImpName('');
      setImpContent('');
      await load();
      notify(isZh ? '配置已导入' : 'Profile imported', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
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
      notify(isZh ? '已保存并验证' : 'Saved and validated', 'success');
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

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
          <Button variant="primary" onClick={() => setSubModalOpen(true)}>
            <Plus size={14} />
            {isZh ? '添加订阅' : 'Add Subscription'}
          </Button>
          <Button variant="tonal" onClick={() => setImportModalOpen(true)}>
            <Upload size={14} />
            {isZh ? '导入 YAML' : 'Import YAML'}
          </Button>
          {progressMsg && <Badge tone="accent">{progressMsg}</Badge>}
        </div>
        <Button size="sm" variant="outline" onClick={() => void load()}>
          <RefreshCw size={13} />
          {isZh ? '刷新' : 'Refresh'}
        </Button>
      </div>

      {profiles.length === 0 ? (
        <Card>
          <EmptyState
            icon={<FileCode2 size={32} />}
            title={isZh ? '暂无配置文件' : 'No profiles yet'}
            hint={isZh ? '支持原生 calibox-core YAML，导入 Clash/Xray/sing-box 时将自动调用 calibox-core convert 转换。' : 'Supports native calibox-core YAML and auto-converts Clash/Xray/sing-box via calibox-core convert.'}
          />
        </Card>
      ) : (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(340px, 1fr))', gap: 14 }}>
          {profiles.map((p) => {
            const sub = p.subscriptionInfo;
            const used = sub ? sub.upload + sub.download : 0;
            const pct = sub && sub.total > 0 ? Math.min(100, (used / sub.total) * 100) : 0;
            return (
              <Card key={p.id} style={{ borderColor: p.active ? 'var(--accent)' : undefined }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 8, marginBottom: 8 }}>
                  <div style={{ minWidth: 0 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                      <strong style={{ fontSize: 15 }}>{p.name}</strong>
                      {p.active && <Badge tone="success">{isZh ? '当前' : 'Active'}</Badge>}
                      <Badge>{p.source}</Badge>
                    </div>
                    <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginTop: 4 }}>
                      {formatBytes(p.byteSize)} · {formatTimestamp(p.updatedAt)}
                    </div>
                  </div>
                </div>

                {sub && sub.total > 0 && (
                  <div style={{ margin: '10px 0' }}>
                    <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 11.5, color: 'var(--text-muted)', marginBottom: 4 }}>
                      <span>{formatBytes(used)} / {formatBytes(sub.total)}</span>
                      {sub.expire && <span>{formatTimestamp(sub.expire)}</span>}
                    </div>
                    <div className="progress-track">
                      <div className="progress-fill" style={{ width: `${pct}%` }} />
                    </div>
                  </div>
                )}

                <div className="toolbar-row" style={{ marginTop: 12 }}>
                  {!p.active && (
                    <Button
                      size="sm"
                      variant="primary"
                      onClick={async () => {
                        try {
                          await tauriApi.activateProfile(p.id);
                          await load();
                          notify(isZh ? '配置已激活' : 'Activated', 'success');
                        } catch (err) {
                          notify(err instanceof Error ? err.message : String(err), 'error');
                        }
                      }}
                    >
                      <CheckCircle2 size={12} />
                      {isZh ? '使用' : 'Activate'}
                    </Button>
                  )}
                  {p.source === 'subscription' && (
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={async () => {
                        try {
                          await tauriApi.refreshProfileSubscription(p.id);
                          await load();
                          notify(isZh ? '订阅已更新' : 'Updated', 'success');
                        } catch (err) {
                          notify(err instanceof Error ? err.message : String(err), 'error');
                        }
                      }}
                    >
                      <RefreshCw size={12} />
                    </Button>
                  )}
                  <Button size="sm" variant="outline" onClick={() => void handleOpenEditor(p)} title={isZh ? '编辑 YAML' : 'Edit YAML'}>
                    <Edit3 size={12} />
                  </Button>
                  <Button size="sm" variant="outline" onClick={() => void handlePreview(p.id)} title={isZh ? '预览编译结果' : 'Preview compiled'}>
                    <Eye size={12} />
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={async () => {
                      await tauriApi.duplicateProfile(p.id);
                      await load();
                    }}
                    title={isZh ? '复制' : 'Duplicate'}
                  >
                    <Copy size={12} />
                  </Button>
                  <Button size="sm" variant="outline" onClick={() => void handleExport(p)} title={isZh ? '导出' : 'Export'}>
                    <Download size={12} />
                  </Button>
                  <Button
                    size="sm"
                    variant="danger"
                    onClick={async () => {
                      await tauriApi.deleteProfile(p.id);
                      await load();
                    }}
                    title={isZh ? '删除' : 'Delete'}
                  >
                    <Trash2 size={12} />
                  </Button>
                </div>
              </Card>
            );
          })}
        </div>
      )}

      {subModalOpen && (
        <Modal
          title={isZh ? '添加订阅配置' : 'Add Subscription'}
          onClose={() => setSubModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setSubModalOpen(false)}>{isZh ? '取消' : 'Cancel'}</Button>
              <Button variant="primary" onClick={() => void handleCreateSub()}>{isZh ? '下载并导入' : 'Download & Import'}</Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input className="m-input" placeholder={isZh ? '名称' : 'Name'} value={subName} onChange={(e) => setSubName(e.target.value)} />
            <input className="m-input" placeholder="https://..." value={subUrl} onChange={(e) => setSubUrl(e.target.value)} />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <select value={subProxyMode} onChange={(e) => setSubProxyMode(e.target.value as 'direct' | 'core')}>
                <option value="direct">{isZh ? '直连下载' : 'Direct'}</option>
                <option value="core">{isZh ? '通过内核下载' : 'Via Core'}</option>
              </select>
              <input className="m-input" type="number" min={1} placeholder={isZh ? '更新间隔（小时）' : 'Interval (hours)'} value={subInterval} onChange={(e) => setSubInterval(e.target.value)} />
            </div>
          </div>
        </Modal>
      )}

      {importModalOpen && (
        <Modal
          title={isZh ? '导入 YAML 配置' : 'Import YAML Profile'}
          wide
          onClose={() => setImportModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setImportModalOpen(false)}>{isZh ? '取消' : 'Cancel'}</Button>
              <Button variant="primary" onClick={() => void handleImportLocal()}>{isZh ? '验证并导入' : 'Validate & Import'}</Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input className="m-input" placeholder={isZh ? '配置名称' : 'Profile name'} value={impName} onChange={(e) => setImpName(e.target.value)} />
            <textarea
              className="m-textarea mono"
              style={{ minHeight: 280 }}
              placeholder={isZh ? '粘贴原生 calibox-core YAML（或 Clash YAML 自动转换）...' : 'Paste native calibox-core YAML (or Clash YAML for auto-convert)...'}
              value={impContent}
              onChange={(e) => setImpContent(e.target.value)}
            />
          </div>
        </Modal>
      )}

      {editorTarget && (
        <Modal
          title={`${isZh ? '编辑' : 'Edit'}: ${editorTarget.name}`}
          wide
          onClose={() => setEditorTarget(null)}
          footer={
            <>
              <Button
                variant="outline"
                onClick={async () => {
                  try {
                    await tauriApi.validateProfileYaml(editorYaml);
                    notify(isZh ? '配置校验通过' : 'YAML is valid', 'success');
                  } catch (err) {
                    notify(err instanceof Error ? err.message : String(err), 'error');
                  }
                }}
              >
                {isZh ? '校验' : 'Validate'}
              </Button>
              <Button variant="primary" onClick={() => void handleSaveEditor()}>
                {isZh ? '保存并重载' : 'Save & Reload'}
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
          title={isZh ? '编译后 runtime.yaml 预览' : 'Compiled runtime.yaml Preview'}
          wide
          onClose={() => setPreviewData(null)}
        >
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 10 }}>
            <Badge>Outbounds: {previewData.outboundsCount}</Badge>
            <Badge>Groups: {previewData.groupsCount}</Badge>
            <Badge>Rules: {previewData.rulesCount}</Badge>
            <Badge>Proxy: :{previewData.proxyPort}</Badge>
            <Badge tone={previewData.tunEnabled ? 'success' : 'default'}>
              TUN: {previewData.tunEnabled ? 'ON' : 'OFF'}
            </Badge>
          </div>
          <div className="code-block" style={{ maxHeight: 440 }}>{previewData.yaml}</div>
        </Modal>
      )}
    </div>
  );
}
