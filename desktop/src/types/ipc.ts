export const TAURI_EVENTS = {
  CORE_DOWNLOAD: 'core-download',
  CORE_STATUS_CHANGED: 'core-status-changed',
  PROFILE_PROGRESS: 'profile-progress',
  PROFILES_UPDATED: 'profiles-updated',
  SYSTEM_PROXY_CHANGED: 'system-proxy-changed',
  TUN_STATUS_CHANGED: 'tun-status-changed',
  TUN_PRIVILEGE_REQUIRED: 'tun-privilege-required',
  GEODATA_DOWNLOAD: 'geodata-download',
  DEEP_LINK_IMPORT: 'deep-link-import',
  OUTBOUND_MODE_CHANGED: 'outbound-mode-changed',
  PROXIES_UPDATED: 'proxies-updated',
  TRAY_COPY_PROXY_ENV: 'tray-copy-proxy-env',
} as const;

export interface GeodataDownload {
  name: string;
  received: number;
  /** 0 if it is not known. */
  total: number;
}

export type CoreRunState = 'stopped' | 'starting' | 'running' | 'stopping' | 'error';
export type CloseAction = 'hide' | 'light' | 'detach' | 'quit';
export type ThemeMode = 'system' | 'light' | 'dark';

export interface ControllerConfig {
  host: string;
  port: number;
  secret: string;
  useTls: boolean;
  source: 'profile' | 'manual';
}

export interface CoreStatus {
  state: CoreRunState;
  pid: number | null;
  binaryPath: string | null;
  version: string | null;
  uptimeSecs: number;
  startedAt: string | null;
  activeProfileId: string | null;
  activeProfileName: string | null;
  controller: ControllerConfig;
  proxyPort: number;
  tunEnabled: boolean;
  error: string | null;
}

export interface PlatformInfo {
  platform: string;
  arch: string;
  coreBinaryName: string;
  coreBinaryPath: string | null;
  tunSupported: boolean;
  privilegeReady: boolean;
  serviceInstalled?: boolean;
  capabilities: string[];
  hint: string;
}

export interface SystemProxyStatus {
  enabled: boolean;
  active?: boolean;
  host: string;
  port: number;
  mode: 'manual' | 'pac' | string;
  pacUrl: string | null;
  bypass: string;
  managed: boolean;
}

export type TunPrivilegeRequest = 'start' | 'enable';

export interface CoreUpdate {
  current: string;
  next: string;
  needsPassword: boolean;
  asked: boolean;
}

/** A core that can be downloaded. */
export interface CoreRelease {
  current: string;
  version: string;
  size: number;
}

export interface TunStatus {
  enabled: boolean;
  supported: boolean;
  privilegeReady: boolean;
  serviceInstalled?: boolean;
  stack: string;
  device: string;
  capabilities: string[];
  hint: string;
}

export interface CaliboxConfigOverrides {
  prependRules: string[];
  appendRules: string[];
  tunStack: string | null;
  tunDevice: string | null;
  tunMtu: number | null;
  tunStrictRoute: boolean | null;
  tunAutoRedirect: boolean | null;
  bypassPrivateRoute: boolean;
  unifiedDelay: boolean | null;
  findProcessMode: string | null;
  snifferEnabled: boolean | null;
  dnsMode: string | null;
  dnsIpv6: boolean | null;
  persistRuntimeConfig: boolean | null;
  onUnprivileged: string | null;
  customYaml: string | null;
}

export interface WindowGeometry {
  width: number;
  height: number;
  x: number | null;
  y: number | null;
  maximized: boolean;
}

export interface WebDavConfig {
  url: string;
  username: string;
  password: string;
  fileName: string;
}

export interface NetworkSwitchRule {
  id: string;
  name: string;
  enabled: boolean;
  transport: 'any' | 'wifi' | 'ethernet' | 'cellular' | string;
  cidr: string;
  gateway: string;
  ssid: string;
  fingerprint: string;
  targetKind: 'group' | 'dialer' | string;
  targetName: string;
  choice: string;
  fallbackChoice: string;
}

export interface BackupRestoreResult {
  settings: AppSettings;
  importedCount: number;
  skippedProfiles: string[];
}

export interface WebDavSnapshotInfo {
  fileName: string;
  modifiedAt: string | null;
  size: number | null;
  encrypted: boolean;
  isLatest: boolean;
}

export interface NetworkEnvironment {
  fingerprint: string;
  transport: string;
  interfaceName: string | null;
  localIp: string | null;
  subnetCidr: string | null;
  gateway: string | null;
  ssid: string | null;
}

export interface NodeHealthSummary {
  samples: number;
  successCount: number;
  successRate: number;
  p50Ms: number | null;
  p95Ms: number | null;
  jitterMs: number | null;
  grade: 'good' | 'warn' | 'bad' | string;
}

export interface NodeHealthSnapshot {
  fingerprint: string;
  environment: NetworkEnvironment;
  nodes: Record<string, NodeHealthSummary>;
}

export interface AppSettings {
  language: string;
  themeMode: ThemeMode;
  accentPreset: string;
  pureBlack: boolean;
  customAccentHex: string | null;
  startCoreOnLaunch: boolean;
  closeAction: CloseAction;
  autoUpdateProfiles: boolean;
  autoConvertClashProfiles: boolean;
  showRegionFlags: boolean;
  foldRelayNodes: boolean;
  trafficHistory: boolean | null;
  coreBinaryPath: string | null;
  checkCoreUpdates: boolean;
  captureConnectionSize: number | null;
  nodeMinWidth: number;
  delayTestUrl: string;
  controllerHost: string;
  controllerPort: number;
  controllerSecret: string;
  protectApi: boolean;
  manualController: ControllerConfig | null;
  systemProxyEnabled?: boolean;
  systemProxyMode: 'manual' | 'pac' | string;
  systemProxyBypass: string;
  pacScript: string | null;
  tunEnabled: boolean | null;
  allowLan: boolean;
  geoipUrl: string | null;
  geositeUrl: string | null;
  configOverrides: CaliboxConfigOverrides;
  windowGeometry: WindowGeometry | null;
  webdav: WebDavConfig;
  autoBackgroundProbe: boolean;
  backgroundProbeIntervalMins: number;
  networkSwitchRules: NetworkSwitchRule[];
}

export interface SubscriptionInfo {
  upload: number;
  download: number;
  total: number;
  expire: number | null;
}

export interface DownloadProxyConfig {
  mode: 'direct' | 'core' | 'custom';
  customUrl?: string | null;
}

export interface AddedNodes {
  nodes: string[];
  group: string | null;
  warnings: string[];
}

export interface ProfileMeta {
  id: string;
  name: string;
  source: 'subscription' | 'local';
  url: string | null;
  headers: Record<string, string>;
  downloadProxy: DownloadProxyConfig;
  updatedAt: string;
  active: boolean;
  byteSize: number;
  subscriptionInfo: SubscriptionInfo | null;
  updateIntervalHours: number | null;
  autoUpdate: boolean;
}

export interface CreateSubscriptionProfileInput {
  name: string;
  url: string;
  headers?: Record<string, string>;
  downloadProxy?: DownloadProxyConfig;
  activate?: boolean;
  updateIntervalHours?: number;
  autoUpdate?: boolean;
}

export interface ImportLocalProfileInput {
  name: string;
  content: string;
  activate?: boolean;
}

export interface UpdateProfileInput {
  id: string;
  name?: string;
  url?: string;
  headers?: Record<string, string>;
  downloadProxy?: DownloadProxyConfig;
  updateIntervalHours?: number | null;
  autoUpdate?: boolean;
}

export interface CompiledProfilePreview {
  yaml: string;
  proxyPort: number;
  controllerUrl: string;
  tunEnabled: boolean;
  rulesCount: number;
  outboundsCount: number;
  groupsCount: number;
}

export interface LogTailResult {
  path: string;
  lines: string[];
}

export interface OutboundIpInfo {
  ip: string;
  country: string | null;
  org: string | null;
  latencyMs: number;
}

export interface ConnectivityTargetResult {
  name: string;
  url: string;
  ok: boolean;
  status: number | null;
  latencyMs: number | null;
  error: string | null;
}

export interface ResourceFileInfo {
  name: string;
  path: string;
  exists: boolean;
  byteSize: number;
  modifiedAt: string | null;
}

export interface DeepLinkImportPayload {
  rawUrl: string;
  url: string;
  name: string | null;
}

export interface CoreStatusEvent {
  status: CoreStatus;
}

export interface ProfileProgressEvent {
  profileId: string | null;
  stage: string;
  downloadedBytes: number;
  totalBytes: number | null;
  message: string | null;
}
