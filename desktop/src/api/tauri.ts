import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { disable as disableAutostart, enable as enableAutostart, isEnabled as isAutostartEnabled } from '@tauri-apps/plugin-autostart';
import {
  TAURI_EVENTS,
  type AppSettings,
  type CompiledProfilePreview,
  type ConnectivityTargetResult,
  type CoreLogLineEvent,
  type CoreStatus,
  type CoreStatusEvent,
  type CreateSubscriptionProfileInput,
  type DeepLinkImportPayload,
  type ImportLocalProfileInput,
  type LogTailResult,
  type OutboundIpInfo,
  type ProfileMeta,
  type ProfileProgressEvent,
  type ResourceFileInfo,
  type SystemProxyStatus,
  type TunStatus,
  type UpdateProfileInput,
  type WebDavConfig,
} from '~/types/ipc';

export const tauriApi = {
  // Core lifecycle
  getCoreStatus: () => invoke<CoreStatus>('get_core_status'),
  startCore: () => invoke<CoreStatus>('start_core'),
  stopCore: () => invoke<CoreStatus>('stop_core'),
  restartCore: () => invoke<CoreStatus>('restart_core'),
  reloadCoreConfig: () => invoke<void>('reload_core_config'),
  validateProfileYaml: (yamlContent: string) =>
    invoke<void>('validate_profile_yaml', { yamlContent }),
  readCoreLogTail: (maxLines = 200) => invoke<LogTailResult>('read_core_log_tail', { maxLines }),
  probeOutboundIp: () => invoke<OutboundIpInfo>('probe_outbound_ip'),
  getLanIps: () => invoke<string[]>('get_lan_ips'),
  probeConnectivity: () => invoke<ConnectivityTargetResult[]>('probe_connectivity'),
  listGeoResources: () => invoke<ResourceFileInfo[]>('list_geo_resources'),
  syncOutboundMode: (mode: string) => invoke<void>('sync_outbound_mode', { mode }),
  syncTrayProxies: () => invoke<void>('sync_tray_proxies'),

  // System Proxy & TUN
  getSystemProxyStatus: () => invoke<SystemProxyStatus>('get_system_proxy_status'),
  setSystemProxy: (enabled: boolean) => invoke<SystemProxyStatus>('set_system_proxy', { enabled }),
  getTunStatus: () => invoke<TunStatus>('get_tun_status'),
  setTunEnabled: (enabled: boolean) => invoke<TunStatus>('set_tun_enabled', { enabled }),
  prepareTunPrivilege: () => invoke<TunStatus>('prepare_tun_privilege'),

  // Profiles
  listProfiles: () => invoke<ProfileMeta[]>('list_profiles'),
  createSubscriptionProfile: (input: CreateSubscriptionProfileInput) =>
    invoke<ProfileMeta>('create_subscription_profile', { input }),
  importLocalProfile: (input: ImportLocalProfileInput) =>
    invoke<ProfileMeta>('import_local_profile', { input }),
  updateProfile: (input: UpdateProfileInput) => invoke<ProfileMeta>('update_profile', { input }),
  refreshProfileSubscription: (id: string) =>
    invoke<ProfileMeta>('refresh_profile_subscription', { id }),
  activateProfile: (id: string) => invoke<ProfileMeta>('activate_profile', { id }),
  deleteProfile: (id: string) => invoke<void>('delete_profile', { id }),
  readProfileYaml: (id: string) => invoke<string>('read_profile_yaml', { id }),
  writeProfileYaml: (id: string, yamlContent: string) =>
    invoke<ProfileMeta>('write_profile_yaml', { id, yamlContent }),
  duplicateProfile: (id: string, newName?: string) =>
    invoke<ProfileMeta>('duplicate_profile', { id, newName: newName ?? null }),
  exportProfileYaml: (id: string, destPath: string) =>
    invoke<void>('export_profile_yaml', { id, destPath }),
  exportTextFile: (destPath: string, content: string) =>
    invoke<void>('export_text_file', { destPath, content }),
  previewCompiledProfile: (id?: string) =>
    invoke<CompiledProfilePreview>('preview_compiled_profile', { id: id ?? null }),
  drainPendingDeepLinks: () => invoke<DeepLinkImportPayload[]>('drain_pending_deep_links'),

  // Settings & Autostart & Window/Tray
  getAppSettings: () => invoke<AppSettings>('get_app_settings'),
  updateAppSettings: (settings: AppSettings) =>
    invoke<AppSettings>('update_app_settings', { settings }),
  openAppDir: (target: 'config' | 'profiles' | 'work' | 'logs') =>
    invoke<void>('open_app_dir', { target }),
  exportBackup: (destPath: string) => invoke<void>('export_backup', { destPath }),
  importBackup: (srcPath: string) => invoke<AppSettings>('import_backup', { srcPath }),
  testWebdavConnection: (config: WebDavConfig) =>
    invoke<string>('test_webdav_connection', { config }),
  webdavUploadBackup: (config?: WebDavConfig) =>
    invoke<string>('webdav_upload_backup', { config: config ?? null }),
  webdavRestoreBackup: (config?: WebDavConfig) =>
    invoke<AppSettings>('webdav_restore_backup', { config: config ?? null }),
  hideToTray: () => invoke<void>('hide_to_tray'),
  enterLightweightMode: () => invoke<void>('enter_lightweight_mode'),
  quitApp: () => invoke<void>('quit_app'),
  isAutostartEnabled: () => isAutostartEnabled(),
  setAutostartEnabled: async (enabled: boolean) => {
    if (enabled) {
      await enableAutostart();
    } else {
      await disableAutostart();
    }
    return isAutostartEnabled();
  },

  // Event listeners
  onCoreStatusChanged: (handler: (event: CoreStatusEvent) => void): Promise<UnlistenFn> =>
    listen<CoreStatusEvent>(TAURI_EVENTS.CORE_STATUS_CHANGED, (e) => handler(e.payload)),
  onProfileProgress: (handler: (event: ProfileProgressEvent) => void): Promise<UnlistenFn> =>
    listen<ProfileProgressEvent>(TAURI_EVENTS.PROFILE_PROGRESS, (e) => handler(e.payload)),
  onProfilesUpdated: (handler: () => void): Promise<UnlistenFn> =>
    listen(TAURI_EVENTS.PROFILES_UPDATED, () => handler()),
  onCoreLogLine: (handler: (event: CoreLogLineEvent) => void): Promise<UnlistenFn> =>
    listen<CoreLogLineEvent>(TAURI_EVENTS.CORE_LOG_LINE, (e) => handler(e.payload)),
  onSystemProxyChanged: (handler: (status: SystemProxyStatus) => void): Promise<UnlistenFn> =>
    listen<SystemProxyStatus>(TAURI_EVENTS.SYSTEM_PROXY_CHANGED, (e) => handler(e.payload)),
  onTunStatusChanged: (handler: (status: TunStatus) => void): Promise<UnlistenFn> =>
    listen<TunStatus>(TAURI_EVENTS.TUN_STATUS_CHANGED, (e) => handler(e.payload)),
  onDeepLinkImport: (handler: (payload: DeepLinkImportPayload) => void): Promise<UnlistenFn> =>
    listen<DeepLinkImportPayload>(TAURI_EVENTS.DEEP_LINK_IMPORT, (ev) => handler(ev.payload)),
  onOutboundModeChanged: (handler: (payload: { mode: string }) => void): Promise<UnlistenFn> =>
    listen<{ mode: string }>(TAURI_EVENTS.OUTBOUND_MODE_CHANGED, (ev) => handler(ev.payload)),
  onProxiesUpdated: (
    handler: (payload: { group: string; node: string }) => void
  ): Promise<UnlistenFn> =>
    listen<{ group: string; node: string }>(TAURI_EVENTS.PROXIES_UPDATED, (ev) =>
      handler(ev.payload)
    ),
  onTrayCopyProxyEnv: (
    handler: (payload: { port: number; command: string }) => void
  ): Promise<UnlistenFn> =>
    listen<{ port: number; command: string }>(TAURI_EVENTS.TRAY_COPY_PROXY_ENV, (ev) =>
      handler(ev.payload)
    ),
};
