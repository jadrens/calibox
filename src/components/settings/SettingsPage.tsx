import { open, save } from '@tauri-apps/plugin-dialog';
import { useAtom, useAtomValue } from 'jotai';
import {
  Cloud,
  Cpu,
  FolderOpen,
  Network,
  Palette,
  RefreshCw,
  Settings,
  Trash2,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, KeyValueRow, Segmented, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import {
  apiConfigAtom,
  appSettingsAtom,
  coreStatusAtom,
  notify,
  tunStatusAtom,
} from '~/store/app';
import { ACCENT_PRESETS } from '~/styles/palette';
import type { RuntimeOverridesResponse } from '~/types/calibox';
import type { AppSettings, PlatformInfo, ResourceFileInfo, ThemeMode } from '~/types/ipc';
import { formatBytes } from '~/utils/format';

type Section = 'general' | 'network' | 'core' | 'backup' | 'appearance';

export function SettingsPage() {
  const { isZh } = useI18n();
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [section, setSection] = useState<Section>('general');
  const [autostart, setAutostart] = useState(false);
  const [platformInfo, setPlatformInfo] = useState<PlatformInfo | null>(null);
  const [resources, setResources] = useState<ResourceFileInfo[]>([]);
  const [overrides, setOverrides] = useState<RuntimeOverridesResponse | null>(null);
  const [coreCfg, setCoreCfg] = useState<Record<string, unknown> | null>(null);
  const [prependText, setPrependText] = useState('');
  const [appendText, setAppendText] = useState('');

  const saveSettings = useCallback(
    async (next: AppSettings) => {
      setSettings(next);
      try {
        const saved = await tauriApi.updateAppSettings(next);
        setSettings(saved);
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err), 'error');
      }
    },
    [setSettings],
  );

  const loadCoreDetails = useCallback(async () => {
    void tauriApi.getPlatformInfo().then(setPlatformInfo).catch(() => {});
    void tauriApi.listGeoResources().then(setResources).catch(() => {});
    if (isRunning) {
      void caliboxApi.getConfigs(apiConfig).then(setCoreCfg).catch(() => {});
      void caliboxApi.getConfigOverrides(apiConfig).then(setOverrides).catch(() => {});
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    void tauriApi.isAutostartEnabled().then(setAutostart);
    setPrependText(settings.configOverrides.prependRules.join('\n'));
    setAppendText(settings.configOverrides.appendRules.join('\n'));
    void loadCoreDetails();
  }, [loadCoreDetails, settings.configOverrides.appendRules, settings.configOverrides.prependRules]);

  const patchCoreCfg = async (patch: Record<string, unknown>) => {
    try {
      await caliboxApi.patchConfigs(apiConfig, patch);
      await loadCoreDetails();
      notify(isZh ? '运行时配置已更新' : 'Runtime config updated', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  return (
    <div className="app-page-inner">
      <div className="settings-layout">
        <nav className="settings-nav">
          {[
            { id: 'general' as Section, icon: Settings, label: isZh ? '常规与系统' : 'General' },
            { id: 'network' as Section, icon: Network, label: isZh ? '网络与 TUN' : 'Network & TUN' },
            { id: 'core' as Section, icon: Cpu, label: isZh ? '内核与运行态' : 'Core & Runtime' },
            { id: 'backup' as Section, icon: Cloud, label: isZh ? '备份与 WebDAV' : 'Backup & Sync' },
            { id: 'appearance' as Section, icon: Palette, label: isZh ? '外观与快捷键' : 'Appearance' },
          ].map((item) => {
            const Icon = item.icon;
            return (
              <button
                key={item.id}
                type="button"
                className={`settings-nav-item ${section === item.id ? 'active' : ''}`}
                onClick={() => setSection(item.id)}
              >
                <Icon size={16} />
                {item.label}
              </button>
            );
          })}
        </nav>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          {section === 'general' && (
            <Card>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '界面语言' : 'Language'}</div>
                </div>
                <Segmented
                  value={settings.language.startsWith('zh') ? 'zh-CN' : 'en-US'}
                  onChange={(lang) => void saveSettings({ ...settings, language: lang })}
                  options={[
                    { value: 'zh-CN', label: '中文' },
                    { value: 'en-US', label: 'English' },
                  ]}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '开机自启' : 'Launch at login'}</div>
                </div>
                <Switch
                  checked={autostart}
                  onChange={async (v) => setAutostart(await tauriApi.setAutostartEnabled(v))}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '启动时自动运行内核' : 'Start core on launch'}</div>
                </div>
                <Switch
                  checked={settings.startCoreOnLaunch}
                  onChange={(v) => void saveSettings({ ...settings, startCoreOnLaunch: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '关闭窗口最小化到托盘' : 'Minimize to tray on close'}</div>
                </div>
                <Switch
                  checked={settings.minimizeToTray}
                  onChange={(v) => void saveSettings({ ...settings, minimizeToTray: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '自动更新订阅' : 'Auto-update subscriptions'}</div>
                </div>
                <Switch
                  checked={settings.autoUpdateProfiles}
                  onChange={(v) => void saveSettings({ ...settings, autoUpdateProfiles: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '自动转换 Clash/Xray/sing-box 订阅' : 'Auto-convert non-native profiles'}</div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                    {isZh ? '导入时调用 calibox-core convert' : 'Uses calibox-core convert on import'}
                  </div>
                </div>
                <Switch
                  checked={settings.autoConvertClashProfiles}
                  onChange={(v) => void saveSettings({ ...settings, autoConvertClashProfiles: v })}
                />
              </div>
              <div className="toolbar-row" style={{ marginTop: 12 }}>
                {(['config', 'profiles', 'work', 'logs'] as const).map((dir) => (
                  <Button key={dir} size="sm" variant="outline" onClick={() => void tauriApi.openAppDir(dir)}>
                    <FolderOpen size={13} />
                    {dir}
                  </Button>
                ))}
                <Button size="sm" variant="danger" onClick={() => void tauriApi.quitApp()}>
                  {isZh ? '退出应用' : 'Quit'}
                </Button>
              </div>
            </Card>
          )}

          {section === 'network' && (
            <Card>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '系统代理模式' : 'System Proxy Mode'}</div>
                </div>
                <Segmented
                  value={settings.systemProxyMode === 'pac' ? 'pac' : 'manual'}
                  onChange={(m) => void saveSettings({ ...settings, systemProxyMode: m })}
                  options={[
                    { value: 'manual', label: 'Manual' },
                    { value: 'pac', label: 'PAC' },
                  ]}
                />
              </div>
              <div style={{ margin: '10px 0' }}>
                <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>
                  {isZh ? '代理绕过列表' : 'Bypass List'}
                </div>
                <input
                  className="m-input"
                  value={settings.systemProxyBypass}
                  onChange={(e) => setSettings({ ...settings, systemProxyBypass: e.target.value })}
                  onBlur={() => void saveSettings(settings)}
                />
              </div>
              {settings.systemProxyMode === 'pac' && (
                <div style={{ margin: '10px 0' }}>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>PAC Script</div>
                  <textarea
                    className="m-textarea mono"
                    value={settings.pacScript ?? ''}
                    onChange={(e) => setSettings({ ...settings, pacScript: e.target.value })}
                    onBlur={() => void saveSettings(settings)}
                  />
                </div>
              )}
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>TUN {isZh ? '权限与状态' : 'Privilege'}</div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>{tunStatus.hint}</div>
                  <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap', marginTop: 4 }}>
                    {tunStatus.capabilities.map((cap) => (
                      <Badge key={cap} tone="success">{cap}</Badge>
                    ))}
                  </div>
                </div>
                {tunStatus.supported && (
                  <Button
                    variant="tonal"
                    size="sm"
                    onClick={async () => {
                      try {
                        setTunStatus(await tauriApi.prepareTunPrivilege());
                        notify(isZh ? '授权完成' : 'Authorized', 'success');
                      } catch (err) {
                        notify(err instanceof Error ? err.message : String(err), 'error');
                      }
                    }}
                  >
                    {isZh ? '授权 Linux 能力' : 'Authorize'}
                  </Button>
                )}
              </div>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 10, marginTop: 10 }}>
                <select
                  value={settings.configOverrides.tunStack ?? 'mixed'}
                  onChange={(e) =>
                    void saveSettings({
                      ...settings,
                      configOverrides: { ...settings.configOverrides, tunStack: e.target.value },
                    })
                  }
                >
                  <option value="mixed">mixed</option>
                  <option value="system">system</option>
                  <option value="smoltcp">smoltcp</option>
                </select>
                <input
                  className="m-input"
                  placeholder="Device (calibox0)"
                  value={settings.configOverrides.tunDevice ?? ''}
                  onChange={(e) =>
                    setSettings({
                      ...settings,
                      configOverrides: { ...settings.configOverrides, tunDevice: e.target.value || null },
                    })
                  }
                  onBlur={() => void saveSettings(settings)}
                />
                <input
                  className="m-input"
                  type="number"
                  placeholder="MTU (1420)"
                  value={settings.configOverrides.tunMtu ?? ''}
                  onChange={(e) =>
                    setSettings({
                      ...settings,
                      configOverrides: {
                        ...settings.configOverrides,
                        tunMtu: e.target.value ? Number.parseInt(e.target.value, 10) : null,
                      },
                    })
                  }
                  onBlur={() => void saveSettings(settings)}
                />
              </div>
            </Card>
          )}

          {section === 'core' && (
            <>
              <Card>
                <KeyValueRow label={isZh ? '平台' : 'Platform'} value={platformInfo ? `${platformInfo.platform} (${platformInfo.arch})` : '-'} />
                <KeyValueRow label={isZh ? '内核二进制' : 'Binary'} value={<span className="mono">{platformInfo?.coreBinaryPath || '-'}</span>} />
                <div style={{ display: 'flex', gap: 8, marginTop: 10 }}>
                  <input
                    className="m-input mono"
                    placeholder={isZh ? '留空自动检测 calibox-core 路径' : 'Auto-detect calibox-core path'}
                    value={settings.coreBinaryPath ?? ''}
                    onChange={(e) => setSettings({ ...settings, coreBinaryPath: e.target.value || null })}
                    onBlur={() => void saveSettings(settings)}
                  />
                  <Button
                    variant="outline"
                    onClick={async () => {
                      const detected = await tauriApi.detectCoreBinary();
                      if (detected) notify(detected, 'success');
                      else notify(isZh ? '未找到二进制' : 'Binary not found', 'error');
                    }}
                  >
                    {isZh ? '检测' : 'Detect'}
                  </Button>
                </div>
              </Card>

              {isRunning && (
                <Card>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
                    <strong>{isZh ? '运行态内核配置 (PATCH /configs)' : 'Runtime Core Config'}</strong>
                    <Button size="sm" variant="outline" onClick={() => void loadCoreDetails()}>
                      <RefreshCw size={12} />
                    </Button>
                  </div>
                  <div className="settings-row">
                    <span>log-level</span>
                    <select
                      value={String(coreCfg?.['log-level'] ?? 'info')}
                      onChange={(e) => void patchCoreCfg({ 'log-level': e.target.value })}
                    >
                      {['debug', 'info', 'warning', 'error', 'silent'].map((l) => (
                        <option key={l} value={l}>{l}</option>
                      ))}
                    </select>
                  </div>
                  <div className="settings-row">
                    <span>sniffing</span>
                    <Switch
                      checked={Boolean(coreCfg?.sniffing)}
                      onChange={(v) => void patchCoreCfg({ sniffing: v })}
                    />
                  </div>
                  <div className="settings-row">
                    <span>unified-delay</span>
                    <Switch
                      checked={Boolean(coreCfg?.['unified-delay'])}
                      onChange={(v) => void patchCoreCfg({ 'unified-delay': v })}
                    />
                  </div>
                  <div className="settings-row">
                    <span>persist-runtime-config</span>
                    <Switch
                      checked={Boolean(coreCfg?.['persist-runtime-config'])}
                      onChange={(v) => void patchCoreCfg({ 'persist-runtime-config': v })}
                    />
                  </div>

                  <div className="toolbar-row" style={{ marginTop: 12 }}>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.flushDns(apiConfig).then(() => notify('DNS flushed', 'success'))}>Flush DNS</Button>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.flushFakeIp(apiConfig).then(() => notify('Fake-IP flushed', 'success'))}>Flush Fake-IP</Button>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.notifyNetworkChanged(apiConfig).then(() => notify('Notified', 'success'))}>Network Changed</Button>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.upgradeGeo(apiConfig).then(() => notify('GEO upgrade triggered', 'success')).catch((e) => notify(String(e), 'error'))}>Upgrade GEO</Button>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.upgradeCore(apiConfig).then(() => notify('Core upgrade triggered', 'success')).catch((e) => notify(String(e), 'error'))}>Upgrade Core</Button>
                    <Button size="sm" variant="outline" onClick={() => void caliboxApi.upgradeUi(apiConfig).then(() => notify('UI upgrade triggered', 'success')).catch((e) => notify(String(e), 'error'))}>Upgrade UI</Button>
                  </div>
                </Card>
              )}

              {overrides && overrides.items.length > 0 && (
                <Card>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
                    <strong>{isZh ? `持久化运行时覆盖 (${overrides.items.length})` : `Persisted Overrides (${overrides.items.length})`}</strong>
                    <Button
                      size="sm"
                      variant="danger"
                      onClick={async () => {
                        await caliboxApi.clearConfigOverrides(apiConfig);
                        await loadCoreDetails();
                      }}
                    >
                      {isZh ? '清空全部' : 'Clear All'}
                    </Button>
                  </div>
                  <div className="data-table-wrap">
                    <table className="data-table">
                      <thead><tr><th>Key</th><th>Category</th><th>Value</th><th>Base</th><th /></tr></thead>
                      <tbody>
                        {overrides.items.map((item) => (
                          <tr key={item.key}>
                            <td className="mono">{item.key}</td>
                            <td><Badge>{item.category}</Badge></td>
                            <td className="mono">{JSON.stringify(item.value)}</td>
                            <td className="mono">{JSON.stringify(item.base_value)}</td>
                            <td style={{ textAlign: 'right' }}>
                              <Button
                                size="sm"
                                variant="danger"
                                onClick={async () => {
                                  await caliboxApi.deleteConfigOverride(apiConfig, item.key);
                                  await loadCoreDetails();
                                }}
                              >
                                <Trash2 size={12} />
                              </Button>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                </Card>
              )}

              <Card>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 12 }}>
                  <div>
                    <div style={{ fontWeight: 600, marginBottom: 4 }}>{isZh ? '前置规则 (Prepend)' : 'Prepend Rules'}</div>
                    <textarea className="m-textarea mono" value={prependText} onChange={(e) => setPrependText(e.target.value)} />
                  </div>
                  <div>
                    <div style={{ fontWeight: 600, marginBottom: 4 }}>{isZh ? '后置规则 (Append)' : 'Append Rules'}</div>
                    <textarea className="m-textarea mono" value={appendText} onChange={(e) => setAppendText(e.target.value)} />
                  </div>
                </div>
                <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 10 }}>
                  <Button
                    size="sm"
                    variant="primary"
                    onClick={() =>
                      void saveSettings({
                        ...settings,
                        configOverrides: {
                          ...settings.configOverrides,
                          prependRules: prependText.split('\n').map((s) => s.trim()).filter(Boolean),
                          appendRules: appendText.split('\n').map((s) => s.trim()).filter(Boolean),
                        },
                      })
                    }
                  >
                    {isZh ? '保存并重载' : 'Save & Reload'}
                  </Button>
                </div>
              </Card>

              <Card>
                <strong style={{ display: 'block', marginBottom: 8 }}>{isZh ? '工作目录数据文件' : 'Work Directory Files'}</strong>
                <div className="data-table-wrap">
                  <table className="data-table">
                    <thead><tr><th>File</th><th>Status</th><th>Size</th></tr></thead>
                    <tbody>
                      {resources.map((r) => (
                        <tr key={r.name}>
                          <td className="mono">{r.name}</td>
                          <td><Badge tone={r.exists ? 'success' : 'default'}>{r.exists ? 'Present' : 'Missing'}</Badge></td>
                          <td className="tabular">{r.exists ? formatBytes(r.byteSize) : '-'}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </Card>
            </>
          )}

          {section === 'backup' && (
            <Card>
              <div className="toolbar-row" style={{ marginBottom: 14 }}>
                <Button
                  variant="primary"
                  onClick={async () => {
                    const dest = await save({ defaultPath: 'calibox-backup.json' });
                    if (!dest) return;
                    await tauriApi.exportBackup(dest);
                    notify(isZh ? '本地备份已导出' : 'Backup exported', 'success');
                  }}
                >
                  {isZh ? '导出本地备份' : 'Export Local Backup'}
                </Button>
                <Button
                  variant="outline"
                  onClick={async () => {
                    const src = await open({ multiple: false });
                    if (typeof src !== 'string') return;
                    const restored = await tauriApi.importBackup(src);
                    setSettings(restored);
                    notify(isZh ? '备份已恢复' : 'Backup restored', 'success');
                  }}
                >
                  {isZh ? '恢复本地备份' : 'Restore Local Backup'}
                </Button>
              </div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                <input className="m-input" placeholder="WebDAV URL" value={settings.webdav.url} onChange={(e) => setSettings({ ...settings, webdav: { ...settings.webdav, url: e.target.value } })} />
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr 1fr', gap: 10 }}>
                  <input className="m-input" placeholder="Username" value={settings.webdav.username} onChange={(e) => setSettings({ ...settings, webdav: { ...settings.webdav, username: e.target.value } })} />
                  <input className="m-input" type="password" placeholder="Password" value={settings.webdav.password} onChange={(e) => setSettings({ ...settings, webdav: { ...settings.webdav, password: e.target.value } })} />
                  <input className="m-input" placeholder="Filename" value={settings.webdav.fileName} onChange={(e) => setSettings({ ...settings, webdav: { ...settings.webdav, fileName: e.target.value } })} />
                </div>
                <div className="toolbar-row">
                  <Button size="sm" variant="outline" onClick={() => void saveSettings(settings).then(() => notify('Saved', 'success'))}>
                    {isZh ? '保存 WebDAV 配置' : 'Save WebDAV'}
                  </Button>
                  <Button size="sm" variant="outline" onClick={async () => {
                    try {
                      notify(await tauriApi.testWebdavConnection(settings.webdav), 'success');
                    } catch (e) { notify(String(e), 'error'); }
                  }}>
                    {isZh ? '测试连接' : 'Test'}
                  </Button>
                  <Button size="sm" variant="tonal" onClick={async () => {
                    try {
                      await tauriApi.webdavUploadBackup(settings.webdav);
                      notify(isZh ? '上传成功' : 'Uploaded', 'success');
                    } catch (e) { notify(String(e), 'error'); }
                  }}>
                    {isZh ? '上传备份' : 'Upload'}
                  </Button>
                  <Button size="sm" variant="outline" onClick={async () => {
                    try {
                      setSettings(await tauriApi.webdavRestoreBackup(settings.webdav));
                      notify(isZh ? '恢复成功' : 'Restored', 'success');
                    } catch (e) { notify(String(e), 'error'); }
                  }}>
                    {isZh ? '从云端恢复' : 'Restore'}
                  </Button>
                </div>
              </div>
            </Card>
          )}

          {section === 'appearance' && (
            <Card>
              <div className="settings-row">
                <span>{isZh ? '主题模式' : 'Theme Mode'}</span>
                <Segmented
                  value={settings.themeMode}
                  onChange={(m: ThemeMode) => void saveSettings({ ...settings, themeMode: m })}
                  options={[
                    { value: 'system', label: isZh ? '跟随系统' : 'System' },
                    { value: 'light', label: isZh ? '浅色' : 'Light' },
                    { value: 'dark', label: isZh ? '深色' : 'Dark' },
                  ]}
                />
              </div>
              <div className="settings-row">
                <span>{isZh ? 'AMOLED 纯黑背景' : 'AMOLED Pure Black'}</span>
                <Switch
                  checked={settings.pureBlack}
                  onChange={(v) => void saveSettings({ ...settings, pureBlack: v })}
                />
              </div>
              <div className="settings-row" style={{ flexWrap: 'wrap' }}>
                <span>{isZh ? '主题色 (Material 3 CIE L*)' : 'Accent Color'}</span>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  {ACCENT_PRESETS.map((p) => (
                    <button
                      key={p.id}
                      type="button"
                      className={`accent-swatch ${settings.accentPreset === p.id ? 'active' : ''}`}
                      style={{ background: p.seed }}
                      title={isZh ? p.nameZh : p.nameEn}
                      onClick={() => void saveSettings({ ...settings, accentPreset: p.id })}
                    />
                  ))}
                  <input
                    className="m-input mono"
                    style={{ width: 96 }}
                    placeholder="#E86A28"
                    value={settings.customAccentHex ?? ''}
                    onChange={(e) => setSettings({ ...settings, customAccentHex: e.target.value, accentPreset: 'custom' })}
                    onBlur={() => void saveSettings(settings)}
                  />
                </div>
              </div>
              <div style={{ marginTop: 14 }}>
                <strong style={{ display: 'block', marginBottom: 6 }}>{isZh ? '快捷键' : 'Shortcuts'}</strong>
                <KeyValueRow label="Ctrl/Cmd + 1..9, 0" value={isZh ? '切换页面' : 'Switch pages'} />
                <KeyValueRow label="Ctrl/Cmd + F / /" value={isZh ? '聚焦搜索' : 'Focus search'} />
                <KeyValueRow label="Ctrl/Cmd + R" value={isZh ? '刷新当前页' : 'Refresh view'} />
              </div>
            </Card>
          )}
        </div>
      </div>
    </div>
  );
}
