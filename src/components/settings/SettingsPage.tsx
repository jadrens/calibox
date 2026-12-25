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
import { Badge, Button, Card, KeyValueRow, Modal, Segmented, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import {
  apiConfigAtom,
  appSettingsAtom,
  coreStatusAtom,
  notify,
  platformInfoAtom,
  tunStatusAtom,
} from '~/store/app';
import { ACCENT_PRESETS } from '~/styles/palette';
import type { RuntimeOverridesResponse } from '~/types/calibox';
import type { AppSettings, ResourceFileInfo, ThemeMode } from '~/types/ipc';
import { formatBytes } from '~/utils/format';

type Section = 'general' | 'network' | 'core' | 'backup' | 'appearance';

export function SettingsPage() {
  const { isZh } = useI18n();
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const [platformInfo, setPlatformInfo] = useAtom(platformInfoAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [section, setSection] = useState<Section>('general');
  const [autostart, setAutostart] = useState(false);
  const [resources, setResources] = useState<ResourceFileInfo[]>([]);
  const [overrides, setOverrides] = useState<RuntimeOverridesResponse | null>(null);
  const [coreCfg, setCoreCfg] = useState<Record<string, unknown> | null>(null);
  const [prependText, setPrependText] = useState('');
  const [appendText, setAppendText] = useState('');
  const [confirmClearOverrides, setConfirmClearOverrides] = useState(false);
  const [confirmDeleteOverrideKey, setConfirmDeleteOverrideKey] = useState<string | null>(null);
  const [confirmRemoveServiceOpen, setConfirmRemoveServiceOpen] = useState(false);
  const [busyServiceAction, setBusyServiceAction] = useState(false);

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
    void tauriApi
      .getPlatformInfo()
      .then((info) => {
        if (info) setPlatformInfo(info);
      })
      .catch(() => {});
    void tauriApi
      .listGeoResources()
      .then((list) => setResources(list ?? []))
      .catch(() => {});
    if (isRunning) {
      void caliboxApi.getConfigs(apiConfig).then(setCoreCfg).catch(() => {});
      void caliboxApi.getConfigOverrides(apiConfig).then(setOverrides).catch(() => {});
    }
  }, [apiConfig, isRunning, setPlatformInfo]);

  useEffect(() => {
    void tauriApi.isAutostartEnabled().then(setAutostart).catch(() => {});
  }, []);

  useEffect(() => {
    void loadCoreDetails();
  }, [loadCoreDetails]);

  const prependJoined = settings.configOverrides.prependRules.join('\n');
  const appendJoined = settings.configOverrides.appendRules.join('\n');
  useEffect(() => {
    setPrependText(prependJoined);
    setAppendText(appendJoined);
  }, [prependJoined, appendJoined]);

  const patchCoreCfg = async (patch: Record<string, unknown>) => {
    try {
      await caliboxApi.patchConfigs(apiConfig, patch);
      await loadCoreDetails();
      notify(isZh ? '运行参数已更新' : 'Runtime setting updated', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const isWindows = platformInfo?.platform === 'windows';
  const isLinux = platformInfo?.platform === 'linux';
  const dirButtons: Array<{ id: 'config' | 'profiles' | 'work' | 'logs'; zh: string; en: string }> = [
    { id: 'config', zh: '设置目录', en: 'Config Folder' },
    { id: 'profiles', zh: '配置目录', en: 'Profiles Folder' },
    { id: 'work', zh: '数据目录', en: 'Data Folder' },
    { id: 'logs', zh: '日志目录', en: 'Logs Folder' },
  ];

  return (
    <div className="app-page-inner">
      <div className="settings-layout">
        <nav className="settings-nav" aria-label={isZh ? '设置分组' : 'Settings sections'}>
          {[
            { id: 'general' as Section, icon: Settings, label: isZh ? '常规与系统' : 'General' },
            { id: 'network' as Section, icon: Network, label: isZh ? '网络与虚拟网卡' : 'Network & TUN' },
            { id: 'core' as Section, icon: Cpu, label: isZh ? '内核与数据' : 'Core & Data' },
            { id: 'backup' as Section, icon: Cloud, label: isZh ? '备份与云同步' : 'Backup & Sync' },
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
                <span>{item.label}</span>
              </button>
            );
          })}
        </nav>

        <div style={{ display: 'flex', flexDirection: 'column', gap: 12, minWidth: 0 }}>
          {section === 'general' && (
            <Card>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '界面语言' : 'Language'}</div>
                </div>
                <Segmented
                  value={settings.language.startsWith('zh') ? 'zh-CN' : 'en-US'}
                  ariaLabel={isZh ? '界面语言' : 'Display language'}
                  onChange={(lang) => void saveSettings({ ...settings, language: lang })}
                  options={[
                    { value: 'zh-CN', label: '中文' },
                    { value: 'en-US', label: 'English' },
                  ]}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '登录系统时自动启动' : 'Launch at login'}</div>
                </div>
                <Switch
                  checked={autostart}
                  ariaLabel={isZh ? '登录系统时自动启动' : 'Launch at login'}
                  onChange={async (v) => setAutostart(await tauriApi.setAutostartEnabled(v))}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '打开应用时自动启动内核' : 'Start core on launch'}</div>
                </div>
                <Switch
                  checked={settings.startCoreOnLaunch}
                  ariaLabel={isZh ? '打开应用时自动启动内核' : 'Start core on launch'}
                  onChange={(v) => void saveSettings({ ...settings, startCoreOnLaunch: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '关闭窗口时最小化到托盘' : 'Minimize to tray on close'}</div>
                </div>
                <Switch
                  checked={settings.minimizeToTray}
                  ariaLabel={isZh ? '关闭窗口时最小化到托盘' : 'Minimize to tray on close'}
                  onChange={(v) => void saveSettings({ ...settings, minimizeToTray: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '后台自动更新订阅' : 'Auto-update subscriptions'}</div>
                </div>
                <Switch
                  checked={settings.autoUpdateProfiles}
                  ariaLabel={isZh ? '后台自动更新订阅' : 'Auto-update subscriptions'}
                  onChange={(v) => void saveSettings({ ...settings, autoUpdateProfiles: v })}
                />
              </div>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>
                    {isZh ? '自动转换第三方订阅格式' : 'Auto-convert third-party profiles'}
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                    {isZh
                      ? '导入外部格式配置文件时自动转换为内核原生格式'
                      : 'Automatically converts Clash, Xray, and sing-box configurations on import'}
                  </div>
                </div>
                <Switch
                  checked={settings.autoConvertClashProfiles}
                  ariaLabel={isZh ? '自动转换第三方订阅格式' : 'Auto-convert third-party profiles'}
                  onChange={(v) => void saveSettings({ ...settings, autoConvertClashProfiles: v })}
                />
              </div>
              <div className="toolbar-row" style={{ marginTop: 14 }}>
                {dirButtons.map((dir) => (
                  <Button
                    key={dir.id}
                    size="sm"
                    variant="outline"
                    onClick={() => void tauriApi.openAppDir(dir.id)}
                  >
                    <FolderOpen size={13} />
                    {isZh ? dir.zh : dir.en}
                  </Button>
                ))}
                <Button size="sm" variant="danger" onClick={() => void tauriApi.quitApp()}>
                  {isZh ? '退出应用' : 'Quit Calibox'}
                </Button>
              </div>
            </Card>
          )}

          {section === 'network' && (
            <Card>
              <div className="settings-row">
                <div>
                  <div style={{ fontWeight: 600 }}>{isZh ? '系统代理方式' : 'System Proxy Mode'}</div>
                </div>
                <Segmented
                  value={settings.systemProxyMode === 'pac' ? 'pac' : 'manual'}
                  ariaLabel={isZh ? '系统代理方式' : 'System proxy mode'}
                  onChange={(m) => void saveSettings({ ...settings, systemProxyMode: m })}
                  options={[
                    { value: 'manual', label: isZh ? '手动代理' : 'Manual' },
                    { value: 'pac', label: isZh ? '自动脚本' : 'PAC Script' },
                  ]}
                />
              </div>
              <div style={{ margin: '10px 0' }}>
                <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>
                  {isZh ? '不经过代理的地址列表' : 'Proxy Bypass Addresses'}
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
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', marginBottom: 4 }}>
                    {isZh ? '自定义自动代理脚本内容' : 'Custom PAC Script'}
                  </div>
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
                  <div style={{ fontWeight: 600 }}>
                    {isZh ? '虚拟网卡运行权限' : 'Virtual Adapter Privileges'}
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                    {tunStatus.privilegeReady
                      ? isZh
                        ? '虚拟网卡权限与组件已就绪，可随时开启全局流量接管。'
                        : 'Virtual adapter privileges and drivers are ready.'
                      : isWindows && tunStatus.capabilities.includes('service-outdated')
                        ? isZh
                          ? '检测到内核已更新，受保护服务目录中的副本为旧版本，请重新授权同步更新。'
                          : 'Core binary was updated; re-authorize to update the protected Windows service copy.'
                        : isWindows
                          ? isZh
                            ? '点击授权将内核与官方驱动复制到受保护的 Program Files 服务目录并注册后台服务。'
                            : 'Authorize to install core and verified drivers into a protected Program Files service directory.'
                          : isZh
                            ? '点击授权以赋予内核创建虚拟网卡与管理路由的系统能力。'
                            : 'Authorize to grant Linux network capabilities for virtual adapter routing.'}
                  </div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                  {tunStatus.supported && (isWindows || isLinux) && (
                    <Button
                      variant={tunStatus.privilegeReady ? 'outline' : 'primary'}
                      size="sm"
                      disabled={busyServiceAction}
                      onClick={async () => {
                        setBusyServiceAction(true);
                        try {
                          const next = await tauriApi.prepareTunPrivilege();
                          setTunStatus(next);
                          await loadCoreDetails();
                          notify(isZh ? '权限配置已完成' : 'Privileges configured', 'success');
                        } catch (err) {
                          notify(err instanceof Error ? err.message : String(err), 'error');
                        } finally {
                          setBusyServiceAction(false);
                        }
                      }}
                    >
                      {isWindows
                        ? tunStatus.capabilities.includes('service-outdated') ||
                          Boolean(tunStatus.serviceInstalled && !tunStatus.privilegeReady)
                          ? isZh
                            ? '重新授权服务'
                            : 'Re-authorize Service'
                          : isZh
                            ? '授权内核服务'
                            : 'Authorize Core Service'
                        : isZh
                          ? '授权网络权限'
                          : 'Grant Network Privileges'}
                    </Button>
                  )}
                  {isWindows && (
                    <Button
                      variant="danger"
                      size="sm"
                      disabled={
                        busyServiceAction ||
                        !(tunStatus.serviceInstalled || platformInfo?.serviceInstalled)
                      }
                      onClick={() => setConfirmRemoveServiceOpen(true)}
                    >
                      <Trash2 size={13} />
                      {isZh ? '移除后台服务' : 'Remove Background Service'}
                    </Button>
                  )}
                </div>
              </div>
              <div
                style={{
                  display: 'grid',
                  gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))',
                  gap: 10,
                  marginTop: 10,
                }}
              >
                <select
                  aria-label={isZh ? '虚拟网卡协议栈' : 'TUN network stack'}
                  value={isWindows ? 'smoltcp' : settings.configOverrides.tunStack ?? 'mixed'}
                  disabled={isWindows}
                  onChange={(e) =>
                    void saveSettings({
                      ...settings,
                      configOverrides: { ...settings.configOverrides, tunStack: e.target.value },
                    })
                  }
                >
                  {!isWindows && (
                    <>
                      <option value="mixed">{isZh ? '混合协议栈' : 'Mixed stack'}</option>
                      <option value="system">{isZh ? '系统协议栈' : 'System stack'}</option>
                    </>
                  )}
                  <option value="smoltcp">{isZh ? '用户态协议栈' : 'Userspace stack'}</option>
                </select>
                <input
                  className="m-input"
                  placeholder={isZh ? '网卡名称（默认 calibox0）' : 'Adapter name (calibox0)'}
                  value={settings.configOverrides.tunDevice ?? ''}
                  onChange={(e) =>
                    setSettings({
                      ...settings,
                      configOverrides: {
                        ...settings.configOverrides,
                        tunDevice: e.target.value || null,
                      },
                    })
                  }
                  onBlur={() => void saveSettings(settings)}
                />
                <input
                  className="m-input"
                  type="number"
                  placeholder={isZh ? '最大传输单元（1500）' : 'MTU (1500)'}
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
                <KeyValueRow
                  label={isZh ? '运行平台' : 'Platform'}
                  value={platformInfo ? `${platformInfo.platform} (${platformInfo.arch})` : '—'}
                />
                <KeyValueRow
                  label={isZh ? '进程编号' : 'Process ID'}
                  value={coreStatus.pid ? String(coreStatus.pid) : isZh ? '未运行或服务模式' : 'Not running / Service'}
                />
                <KeyValueRow
                  label={isZh ? '内核程序路径' : 'Core Binary'}
                  value={<span className="mono">{platformInfo?.coreBinaryPath || coreStatus.binaryPath || '—'}</span>}
                />
                <KeyValueRow
                  label={isZh ? '控制接口地址' : 'Controller Endpoint'}
                  value={`${coreStatus.controller.host}:${coreStatus.controller.port}`}
                />
                <div style={{ display: 'flex', gap: 8, marginTop: 10 }}>
                  <input
                    className="m-input mono"
                    placeholder={isZh ? '留空自动查找内置内核程序' : 'Leave empty to auto-detect bundled core'}
                    value={settings.coreBinaryPath ?? ''}
                    onChange={(e) =>
                      setSettings({ ...settings, coreBinaryPath: e.target.value || null })
                    }
                    onBlur={() => void saveSettings(settings)}
                  />
                  <Button
                    variant="outline"
                    onClick={async () => {
                      const detected = await tauriApi.detectCoreBinary();
                      if (detected) notify(detected, 'success');
                      else notify(isZh ? '未找到内核文件' : 'Core binary not found', 'error');
                    }}
                  >
                    {isZh ? '检测路径' : 'Detect'}
                  </Button>
                </div>
                {isWindows && (
                  <div className="settings-row" style={{ marginTop: 10, paddingBottom: 0 }}>
                    <div>
                      <div style={{ fontWeight: 600 }}>
                        {isZh ? 'Windows 后台内核服务' : 'Windows Background Service'}
                      </div>
                      <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                        {tunStatus.serviceInstalled || platformInfo?.serviceInstalled
                          ? isZh
                            ? '已安装受保护的 Program Files 后台服务，可随时安全停止并彻底移除。'
                            : 'Protected Program Files background service is installed.'
                          : isZh
                            ? '当前未安装后台服务。'
                            : 'Background service is not currently installed.'}
                      </div>
                    </div>
                    <Button
                      variant="danger"
                      size="sm"
                      disabled={
                        busyServiceAction ||
                        !(tunStatus.serviceInstalled || platformInfo?.serviceInstalled)
                      }
                      onClick={() => setConfirmRemoveServiceOpen(true)}
                    >
                      <Trash2 size={13} />
                      {isZh ? '移除后台服务' : 'Remove Background Service'}
                    </Button>
                  </div>
                )}
              </Card>

              {isRunning && (
                <Card>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
                    <strong>{isZh ? '运行参数调节' : 'Runtime Parameters'}</strong>
                    <Button
                      size="icon"
                      variant="outline"
                      title={isZh ? '刷新运行参数' : 'Refresh runtime parameters'}
                      aria-label={isZh ? '刷新运行参数' : 'Refresh runtime parameters'}
                      onClick={() => void loadCoreDetails()}
                    >
                      <RefreshCw size={13} />
                    </Button>
                  </div>
                  <div className="settings-row">
                    <span>{isZh ? '日志记录级别' : 'Log Level'}</span>
                    <select
                      aria-label={isZh ? '日志记录级别' : 'Log level'}
                      value={String(coreCfg?.['log-level'] ?? 'info')}
                      onChange={(e) => void patchCoreCfg({ 'log-level': e.target.value })}
                    >
                      <option value="debug">{isZh ? '调试' : 'Debug'}</option>
                      <option value="info">{isZh ? '信息' : 'Info'}</option>
                      <option value="warning">{isZh ? '警告' : 'Warning'}</option>
                      <option value="error">{isZh ? '错误' : 'Error'}</option>
                      <option value="silent">{isZh ? '静默' : 'Silent'}</option>
                    </select>
                  </div>
                  <div className="settings-row">
                    <span>{isZh ? '流量域名嗅探' : 'Traffic Domain Sniffing'}</span>
                    <Switch
                      checked={Boolean(coreCfg?.sniffing)}
                      ariaLabel={isZh ? '流量域名嗅探' : 'Traffic domain sniffing'}
                      onChange={(v) => void patchCoreCfg({ sniffing: v })}
                    />
                  </div>
                  <div className="settings-row">
                    <span>{isZh ? '统一延迟测速（扣除握手耗时）' : 'Unified Delay Measurement'}</span>
                    <Switch
                      checked={Boolean(coreCfg?.['unified-delay'])}
                      ariaLabel={isZh ? '统一延迟测速' : 'Unified delay measurement'}
                      onChange={(v) => void patchCoreCfg({ 'unified-delay': v })}
                    />
                  </div>
                  <div className="settings-row">
                    <span>{isZh ? '重启后保留运行时修改' : 'Persist Runtime Overrides'}</span>
                    <Switch
                      checked={Boolean(coreCfg?.['persist-runtime-config'])}
                      ariaLabel={isZh ? '重启后保留运行时修改' : 'Persist runtime overrides'}
                      onChange={(v) => void patchCoreCfg({ 'persist-runtime-config': v })}
                    />
                  </div>

                  <div className="toolbar-row" style={{ marginTop: 12 }}>
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() =>
                        void caliboxApi
                          .flushDns(apiConfig)
                          .then(() => notify(isZh ? '已清空解析缓存' : 'DNS cache flushed', 'success'))
                      }
                    >
                      {isZh ? '清空解析缓存' : 'Flush DNS'}
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() =>
                        void caliboxApi
                          .flushFakeIp(apiConfig)
                          .then(() => notify(isZh ? '已清空虚拟地址' : 'Fake-IP cache flushed', 'success'))
                      }
                    >
                      {isZh ? '清空虚拟地址' : 'Flush Fake-IP'}
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() =>
                        void caliboxApi
                          .notifyNetworkChanged(apiConfig)
                          .then(() => notify(isZh ? '已重置上游网络会话' : 'Network sessions refreshed', 'success'))
                      }
                    >
                      {isZh ? '重连网络会话' : 'Refresh Network'}
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() =>
                        void caliboxApi
                          .upgradeGeo(apiConfig)
                          .then(() => notify(isZh ? '地理数据库已更新' : 'Geo databases updated', 'success'))
                          .catch((e) => notify(String(e), 'error'))
                      }
                    >
                      {isZh ? '更新地理数据库' : 'Update Geo Data'}
                    </Button>
                  </div>
                </Card>
              )}

              {overrides && overrides.items.length > 0 && (
                <Card>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
                    <strong>
                      {isZh
                        ? `已保存的运行时修改（${overrides.items.length}）`
                        : `Saved Runtime Overrides (${overrides.items.length})`}
                    </strong>
                    <Button
                      size="sm"
                      variant="danger"
                      onClick={() => setConfirmClearOverrides(true)}
                    >
                      {isZh ? '恢复默认' : 'Reset All'}
                    </Button>
                  </div>
                  <div className="data-table-wrap">
                    <table className="data-table">
                      <thead>
                        <tr>
                          <th>{isZh ? '选项键名' : 'Option'}</th>
                          <th>{isZh ? '分类' : 'Category'}</th>
                          <th>{isZh ? '当前值' : 'Current'}</th>
                          <th>{isZh ? '配置原值' : 'Original'}</th>
                          <th style={{ width: 50 }} />
                        </tr>
                      </thead>
                      <tbody>
                        {overrides.items.map((item) => (
                          <tr key={item.key}>
                            <td className="mono">{item.key}</td>
                            <td>
                              <Badge>{item.category}</Badge>
                            </td>
                            <td className="mono">{JSON.stringify(item.value)}</td>
                            <td className="mono">{JSON.stringify(item.base_value)}</td>
                            <td style={{ textAlign: 'right' }}>
                              <Button
                                size="icon"
                                variant="ghost"
                                title={isZh ? '删除此项修改' : 'Delete override'}
                                aria-label={isZh ? '删除此项修改' : 'Delete override'}
                                onClick={() => setConfirmDeleteOverrideKey(item.key)}
                              >
                                <Trash2 size={14} />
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
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))', gap: 12 }}>
                  <div>
                    <div style={{ fontWeight: 600, marginBottom: 4 }}>
                      {isZh ? '全局前置规则' : 'Prepend Route Rules'}
                    </div>
                    <textarea
                      className="m-textarea mono"
                      value={prependText}
                      onChange={(e) => setPrependText(e.target.value)}
                    />
                  </div>
                  <div>
                    <div style={{ fontWeight: 600, marginBottom: 4 }}>
                      {isZh ? '全局后置规则' : 'Append Route Rules'}
                    </div>
                    <textarea
                      className="m-textarea mono"
                      value={appendText}
                      onChange={(e) => setAppendText(e.target.value)}
                    />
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
                          prependRules: prependText
                            .split('\n')
                            .map((s) => s.trim())
                            .filter(Boolean),
                          appendRules: appendText
                            .split('\n')
                            .map((s) => s.trim())
                            .filter(Boolean),
                        },
                      })
                    }
                  >
                    {isZh ? '保存附加规则' : 'Save Custom Rules'}
                  </Button>
                </div>
              </Card>

              <Card>
                <strong style={{ display: 'block', marginBottom: 8 }}>
                  {isZh ? '数据目录文件状态' : 'Data Directory Files'}
                </strong>
                <div className="data-table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>{isZh ? '文件名' : 'File'}</th>
                        <th style={{ width: '24%' }}>{isZh ? '状态' : 'Status'}</th>
                        <th className="num" style={{ width: '22%' }}>{isZh ? '文件大小' : 'Size'}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {resources.map((r) => (
                        <tr key={r.name}>
                          <td className="mono">{r.name}</td>
                          <td>
                            <Badge tone={r.exists ? 'success' : 'default'}>
                              {r.exists ? (isZh ? '已就绪' : 'Present') : isZh ? '未生成' : 'Not created'}
                            </Badge>
                          </td>
                          <td className="num">{r.exists ? formatBytes(r.byteSize) : '—'}</td>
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
                  {isZh ? '从本地文件恢复' : 'Restore Local Backup'}
                </Button>
              </div>
              <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                <input
                  className="m-input"
                  placeholder={isZh ? '云同步服务地址（https://...）' : 'WebDAV server URL (https://...)'}
                  value={settings.webdav.url}
                  onChange={(e) =>
                    setSettings({
                      ...settings,
                      webdav: { ...settings.webdav, url: e.target.value },
                    })
                  }
                />
                <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))', gap: 10 }}>
                  <input
                    className="m-input"
                    placeholder={isZh ? '登录账号' : 'Username'}
                    value={settings.webdav.username}
                    onChange={(e) =>
                      setSettings({
                        ...settings,
                        webdav: { ...settings.webdav, username: e.target.value },
                      })
                    }
                  />
                  <input
                    className="m-input"
                    type="password"
                    placeholder={isZh ? '登录密码' : 'Password'}
                    value={settings.webdav.password}
                    onChange={(e) =>
                      setSettings({
                        ...settings,
                        webdav: { ...settings.webdav, password: e.target.value },
                      })
                    }
                  />
                  <input
                    className="m-input"
                    placeholder={isZh ? '备份文件名' : 'Backup filename'}
                    value={settings.webdav.fileName}
                    onChange={(e) =>
                      setSettings({
                        ...settings,
                        webdav: { ...settings.webdav, fileName: e.target.value },
                      })
                    }
                  />
                </div>
                <div className="toolbar-row">
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={() =>
                      void saveSettings(settings).then(() =>
                        notify(isZh ? '同步设置已保存' : 'Sync settings saved', 'success'),
                      )
                    }
                  >
                    {isZh ? '保存设置' : 'Save Settings'}
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={async () => {
                      try {
                        await tauriApi.testWebdavConnection(settings.webdav);
                        notify(isZh ? '云端连接正常' : 'Connection succeeded', 'success');
                      } catch (e) {
                        notify(String(e), 'error');
                      }
                    }}
                  >
                    {isZh ? '测试连接' : 'Test Connection'}
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={async () => {
                      try {
                        await tauriApi.webdavUploadBackup(settings.webdav);
                        notify(isZh ? '备份已上传至云端' : 'Uploaded backup', 'success');
                      } catch (e) {
                        notify(String(e), 'error');
                      }
                    }}
                  >
                    {isZh ? '上传备份' : 'Upload Backup'}
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    onClick={async () => {
                      try {
                        setSettings(await tauriApi.webdavRestoreBackup(settings.webdav));
                        notify(isZh ? '已从云端恢复备份' : 'Restored from cloud', 'success');
                      } catch (e) {
                        notify(String(e), 'error');
                      }
                    }}
                  >
                    {isZh ? '从云端恢复' : 'Restore from Cloud'}
                  </Button>
                </div>
              </div>
            </Card>
          )}

          {section === 'appearance' && (
            <Card>
              <div className="settings-row">
                <span>{isZh ? '界面深浅模式' : 'Theme Mode'}</span>
                <Segmented
                  value={settings.themeMode}
                  ariaLabel={isZh ? '界面深浅模式' : 'Theme mode'}
                  onChange={(m: ThemeMode) => void saveSettings({ ...settings, themeMode: m })}
                  options={[
                    { value: 'system', label: isZh ? '跟随系统' : 'System' },
                    { value: 'light', label: isZh ? '浅色' : 'Light' },
                    { value: 'dark', label: isZh ? '深色' : 'Dark' },
                  ]}
                />
              </div>
              <div className="settings-row">
                <span>{isZh ? '深色模式下使用纯黑背景' : 'Pure Black Dark Background'}</span>
                <Switch
                  checked={settings.pureBlack}
                  ariaLabel={isZh ? '深色模式下使用纯黑背景' : 'Pure black dark background'}
                  onChange={(v) => void saveSettings({ ...settings, pureBlack: v })}
                />
              </div>
              <div className="settings-row" style={{ flexWrap: 'wrap' }}>
                <span>{isZh ? '主题强调色' : 'Accent Color'}</span>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  {ACCENT_PRESETS.map((p) => {
                    const label = isZh ? p.nameZh : p.nameEn;
                    return (
                      <button
                        key={p.id}
                        type="button"
                        className={`accent-swatch ${settings.accentPreset === p.id ? 'active' : ''}`}
                        style={{ background: p.seed }}
                        title={label}
                        aria-label={label}
                        aria-pressed={settings.accentPreset === p.id}
                        onClick={() => void saveSettings({ ...settings, accentPreset: p.id })}
                      />
                    );
                  })}
                  <input
                    className="m-input mono"
                    style={{ width: 96 }}
                    aria-label={isZh ? '自定义十六进制颜色' : 'Custom hex color'}
                    placeholder="#D95D24"
                    value={settings.customAccentHex ?? ''}
                    onChange={(e) =>
                      setSettings({
                        ...settings,
                        customAccentHex: e.target.value,
                        accentPreset: 'custom',
                      })
                    }
                    onBlur={() => void saveSettings(settings)}
                  />
                </div>
              </div>
              <div style={{ marginTop: 14 }}>
                <strong style={{ display: 'block', marginBottom: 6 }}>
                  {isZh ? '键盘快捷键' : 'Keyboard Shortcuts'}
                </strong>
                <KeyValueRow
                  label={isZh ? '切换各个页面' : 'Switch pages'}
                  value="Ctrl + 1–9, 0"
                />
                <KeyValueRow
                  label={isZh ? '定位当前页搜索框' : 'Focus search input'}
                  value="Ctrl + F / /"
                />
                <KeyValueRow
                  label={isZh ? '刷新当前页数据' : 'Refresh active page'}
                  value="Ctrl + R"
                />
              </div>
            </Card>
          )}
        </div>
      </div>

      {confirmClearOverrides && (
        <Modal
          title={isZh ? '确认恢复默认运行时配置' : 'Reset Runtime Overrides'}
          onClose={() => setConfirmClearOverrides(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmClearOverrides(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.clearConfigOverrides(apiConfig);
                  setConfirmClearOverrides(false);
                  await loadCoreDetails();
                }}
              >
                <Trash2 size={13} />
                {isZh ? '确认清空' : 'Reset All'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? '此操作将清除所有已保存的运行时配置覆盖项并恢复为配置文件原值。是否继续？'
              : 'This clears all persisted runtime configuration overrides and restores profile defaults.'}
          </p>
        </Modal>
      )}

      {confirmDeleteOverrideKey && (
        <Modal
          title={isZh ? '确认删除运行时修改' : 'Delete Runtime Override'}
          onClose={() => setConfirmDeleteOverrideKey(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmDeleteOverrideKey(null)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.deleteConfigOverride(apiConfig, confirmDeleteOverrideKey);
                  setConfirmDeleteOverrideKey(null);
                  await loadCoreDetails();
                }}
              >
                <Trash2 size={13} />
                {isZh ? '删除' : 'Delete'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? `确定删除配置项「${confirmDeleteOverrideKey}」的运行时覆盖吗？`
              : `Delete the runtime override for "${confirmDeleteOverrideKey}"?`}
          </p>
        </Modal>
      )}

      {confirmRemoveServiceOpen && (
        <Modal
          title={isZh ? '确认移除后台服务' : 'Remove Background Service'}
          onClose={() => setConfirmRemoveServiceOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmRemoveServiceOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                disabled={busyServiceAction}
                onClick={async () => {
                  setBusyServiceAction(true);
                  try {
                    const next = await tauriApi.removeTunService();
                    setTunStatus(next);
                    setConfirmRemoveServiceOpen(false);
                    await loadCoreDetails();
                    notify(
                      isZh ? '后台服务与受保护目录已移除' : 'Background service removed',
                      'success',
                    );
                  } catch (err) {
                    notify(err instanceof Error ? err.message : String(err), 'error');
                  } finally {
                    setBusyServiceAction(false);
                  }
                }}
              >
                <Trash2 size={13} />
                {isZh ? '确认移除' : 'Remove'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? '此操作将停止并注销 Windows 后台内核服务，同时清理 Program Files 下的专用受保护服务目录。移除后虚拟网卡需重新授权方可使用，是否继续？'
              : 'This stops and unregisters the Windows background service and deletes its dedicated protected directory under Program Files.'}
          </p>
        </Modal>
      )}
    </div>
  );
}
