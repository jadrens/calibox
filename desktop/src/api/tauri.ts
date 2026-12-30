import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import {
  disable as disableAutostart,
  enable as enableAutostart,
  isEnabled as isAutostartEnabled,
} from '@tauri-apps/plugin-autostart';
import {
  TAURI_EVENTS,
  type AppSettings,
  type BackupRestoreResult,
  type CompiledProfilePreview,
  type ConnectivityTargetResult,
  type CoreRelease,
  type CoreStatus,
  type CoreStatusEvent,
  type CoreUpdate,
  type CreateSubscriptionProfileInput,
  type DeepLinkImportPayload,
  type GeodataDownload,
  type ImportLocalProfileInput,
  type LogTailResult,
  type NetworkEnvironment,
  type NodeHealthSnapshot,
  type OutboundIpInfo,
  type PlatformInfo,
  type AddedNodes,
  type ProfileMeta,
  type ProfileProgressEvent,
  type ResourceFileInfo,
  type SystemProxyStatus,
  type ThemeMode,
  type TunPrivilegeRequest,
  type TunStatus,
  type UpdateProfileInput,
  type WebDavConfig,
  type WebDavSnapshotInfo,
} from '~/types/ipc';

export const tauriApi = {
  // Core & platform
  getCoreStatus: () => invoke<CoreStatus>('get_core_status'),
  getGeodataDownload: () => invoke<GeodataDownload | null>('get_geodata_download'),
  startCore: () => invoke<CoreStatus>('start_core'),
  stopCore: () => invoke<CoreStatus>('stop_core'),
  restartCore: () => invoke<CoreStatus>('restart_core'),
  getCoreUpdate: () => invoke<CoreUpdate | null>('get_core_update'),
  updateCore: () => invoke<CoreStatus>('update_core'),
  checkCoreRelease: () => invoke<CoreRelease | null>('check_core_release'),
  changeCore: (download: boolean) => invoke<CoreStatus>('change_core', { download }),
  /** The newest core on this computer and the one of the app. */
  coreVersions: () => invoke<[string, string]>('core_versions'),
  onCoreDownload: (cb: (percent: number) => void): Promise<UnlistenFn> =>
    listen<number>(TAURI_EVENTS.CORE_DOWNLOAD, (event) => cb(event.payload)),
  reloadCoreConfig: () => invoke<void>('reload_core_config'),
  validateProfileYaml: (yamlContent: string) =>
    invoke<void>('validate_profile_yaml', { yamlContent }),
  readCoreLogTail: (maxLines = 250) => invoke<LogTailResult>('read_core_log_tail', { maxLines }),
  detectCoreBinary: () => invoke<string | null>('detect_core_binary'),
  getPlatformInfo: () => invoke<PlatformInfo>('get_platform_info'),

  // System Proxy & TUN
  getSystemProxyStatus: () => invoke<SystemProxyStatus>('get_system_proxy_status'),
  setSystemProxy: (enabled: boolean) => invoke<SystemProxyStatus>('set_system_proxy', { enabled }),
  getTunStatus: () => invoke<TunStatus>('get_tun_status'),
  setTunEnabled: (enabled: boolean) => invoke<TunStatus>('set_tun_enabled', { enabled }),
  takeTunPrivilegeRequest: () =>
    invoke<TunPrivilegeRequest | null>('take_tun_privilege_request'),
  prepareTunPrivilege: () => invoke<TunStatus>('prepare_tun_privilege'),
  removeTunService: () => invoke<TunStatus>('remove_tun_service'),

  // Profiles
  listProfiles: () => invoke<ProfileMeta[]>('list_profiles'),
  createSubscriptionProfile: (input: CreateSubscriptionProfileInput) =>
    invoke<ProfileMeta>('create_subscription_profile', { input }),
  importLocalProfile: (input: ImportLocalProfileInput) =>
    invoke<ProfileMeta>('import_local_profile', { input }),
  importLocalProfileFromDialog: (activate?: boolean) =>
    invoke<ProfileMeta | null>('import_local_profile_from_dialog', { activate: activate ?? null }),
  updateProfile: (input: UpdateProfileInput) => invoke<ProfileMeta>('update_profile', { input }),
  refreshProfileSubscription: (id: string) =>
    invoke<ProfileMeta>('refresh_profile_subscription', { id }),
  activateProfile: (id: string) => invoke<ProfileMeta>('activate_profile', { id }),
  deleteProfile: (id: string) => invoke<void>('delete_profile', { id }),
  readProfileYaml: (id: string) => invoke<string>('read_profile_yaml', { id }),
  writeProfileYaml: (id: string, yamlContent: string) =>
    invoke<ProfileMeta>('write_profile_yaml', { id, yamlContent }),
  addProfileNodes: (id: string, links: string) =>
    invoke<AddedNodes>('add_profile_nodes', { id, links }),
  duplicateProfile: (id: string, newName?: string) =>
    invoke<ProfileMeta>('duplicate_profile', { id, newName: newName ?? null }),
  exportProfileYaml: (id: string) => invoke<boolean>('export_profile_yaml', { id }),
  previewCompiledProfile: (id?: string) =>
    invoke<CompiledProfilePreview>('preview_compiled_profile', { id: id ?? null }),
  drainPendingDeepLinks: () => invoke<DeepLinkImportPayload[]>('drain_pending_deep_links'),

  // Settings, diagnostics, backup, window/tray
  getAppSettings: () => invoke<AppSettings>('get_app_settings'),
  updateAppSettings: (settings: AppSettings) =>
    invoke<AppSettings>('update_app_settings', { settings }),
  selectCoreBinary: () => invoke<AppSettings | null>('select_core_binary'),
  probeOutboundIp: () => invoke<OutboundIpInfo>('probe_outbound_ip'),
  getLanIps: () => invoke<string[]>('get_lan_ips'),
  getProxyEnvCommand: () => invoke<string>('get_proxy_env_command'),
  probeConnectivity: () => invoke<ConnectivityTargetResult[]>('probe_connectivity'),
  listGeoResources: () => invoke<ResourceFileInfo[]>('list_geo_resources'),
  openAppDir: (target: 'config' | 'profiles' | 'work' | 'logs') =>
    invoke<void>('open_app_dir', { target }),
  openDnsLeakDocs: (zh: boolean) => invoke<void>('open_dns_leak_docs', { zh }),
  exportTextFile: (defaultName: string, content: string) =>
    invoke<boolean>('export_text_file', { defaultName, content }),
  exportBackup: (password?: string) =>
    invoke<boolean>('export_backup', { password: password ?? null }),
  importBackup: (password?: string, skipInvalid = true) =>
    invoke<BackupRestoreResult | null>('import_backup', {
      password: password ?? null,
      skipInvalid,
    }),
  testWebdavConnection: (config: WebDavConfig) =>
    invoke<string>('test_webdav_connection', { config }),
  webdavListBackups: (config?: WebDavConfig) =>
    invoke<WebDavSnapshotInfo[]>('webdav_list_backups', { config: config ?? null }),
  webdavUploadBackup: (config?: WebDavConfig, password?: string) =>
    invoke<string>('webdav_upload_backup', {
      config: config ?? null,
      password: password ?? null,
    }),
  webdavRestoreBackup: (
    config?: WebDavConfig,
    snapshotFile?: string,
    password?: string,
    skipInvalid = true,
  ) =>
    invoke<BackupRestoreResult>('webdav_restore_backup', {
      config: config ?? null,
      snapshotFile: snapshotFile ?? null,
      password: password ?? null,
      skipInvalid,
    }),
  getNetworkEnvironment: () => invoke<NetworkEnvironment>('get_network_environment'),
  getNodeHealth: (fingerprint?: string) =>
    invoke<NodeHealthSnapshot>('get_node_health', { fingerprint: fingerprint ?? null }),
  recordNodeProbes: (samples: Record<string, number>, fingerprint?: string) =>
    invoke<NodeHealthSnapshot>('record_node_probes', {
      samples,
      fingerprint: fingerprint ?? null,
    }),
  clearNodeHealth: () => invoke<void>('clear_node_health'),
  syncOutboundMode: (mode: string) => invoke<void>('sync_outbound_mode', { mode }),
  syncTrayProxies: () => invoke<void>('sync_tray_proxies'),
  /** Makes the title bar match the page. */
  setWindowTheme: (mode: ThemeMode, background: string, text: string) =>
    invoke<void>('set_window_theme', { mode, background, text }),
  hideToTray: () => invoke<void>('hide_to_tray'),
  enterLightweightMode: () => invoke<void>('enter_lightweight_mode'),
  quitApp: (keepCore: boolean) => invoke<void>('quit_app', { keepCore }),
  isAutostartEnabled: () => isAutostartEnabled().catch(() => false),
  setAutostartEnabled: async (enabled: boolean) => {
    if (enabled) {
      await enableAutostart();
      await invoke<void>('sync_autostart_entry').catch(() => {});
    } else {
      await disableAutostart();
    }
    return isAutostartEnabled();
  },

  // Events
  onCoreStatusChanged: (handler: (ev: CoreStatusEvent) => void): Promise<UnlistenFn> =>
    listen<CoreStatusEvent>(TAURI_EVENTS.CORE_STATUS_CHANGED, (e) => handler(e.payload)),
  onProfileProgress: (handler: (ev: ProfileProgressEvent) => void): Promise<UnlistenFn> =>
    listen<ProfileProgressEvent>(TAURI_EVENTS.PROFILE_PROGRESS, (e) => handler(e.payload)),
  onProfilesUpdated: (handler: () => void): Promise<UnlistenFn> =>
    listen(TAURI_EVENTS.PROFILES_UPDATED, () => handler()),
  onSystemProxyChanged: (handler: (st: SystemProxyStatus) => void): Promise<UnlistenFn> =>
    listen<SystemProxyStatus>(TAURI_EVENTS.SYSTEM_PROXY_CHANGED, (e) => handler(e.payload)),
  onTunStatusChanged: (handler: (st: TunStatus) => void): Promise<UnlistenFn> =>
    listen<TunStatus>(TAURI_EVENTS.TUN_STATUS_CHANGED, (e) => handler(e.payload)),
  onTunPrivilegeRequired: (handler: () => void): Promise<UnlistenFn> =>
    listen(TAURI_EVENTS.TUN_PRIVILEGE_REQUIRED, () => handler()),
  onGeodataDownload: (handler: (progress: GeodataDownload | null) => void): Promise<UnlistenFn> =>
    listen<GeodataDownload | null>(TAURI_EVENTS.GEODATA_DOWNLOAD, (e) => handler(e.payload)),
  onDeepLinkImport: (handler: (p: DeepLinkImportPayload) => void): Promise<UnlistenFn> =>
    listen<DeepLinkImportPayload>(TAURI_EVENTS.DEEP_LINK_IMPORT, (e) => handler(e.payload)),
  onOutboundModeChanged: (handler: (p: { mode: string }) => void): Promise<UnlistenFn> =>
    listen<{ mode: string }>(TAURI_EVENTS.OUTBOUND_MODE_CHANGED, (e) => handler(e.payload)),
  onProxiesUpdated: (handler: () => void): Promise<UnlistenFn> =>
    listen(TAURI_EVENTS.PROXIES_UPDATED, () => handler()),
  onTrayCopyProxyEnv: (handler: (p: { port: number; command: string }) => void): Promise<UnlistenFn> =>
    listen<{ port: number; command: string }>(TAURI_EVENTS.TRAY_COPY_PROXY_ENV, (e) =>
      handler(e.payload),
    ),
};
