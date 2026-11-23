export type CoreRunState = 'stopped' | 'starting' | 'running' | 'stopping' | 'error';

export type ControllerSource = 'managed' | 'profile' | 'manual';

export interface ControllerConfig {
  host: string;
  port: number;
  secret: string;
  source: ControllerSource;
}

export interface CoreStatus {
  state: CoreRunState;
  pid: number | null;
  version: string | null;
  binaryPath: string | null;
  startedAt: string | null;
  controller: ControllerConfig;
  tunEnabled: boolean;
  systemProxyEnabled: boolean;
  error: string | null;
}

export interface SystemProxyStatus {
  enabled: boolean;
  host: string;
  port: number;
  bypass: string;
  mode?: 'manual' | 'pac';
  pacUrl?: string | null;
}

export type TunElevationMethod = 'none' | 'capabilities' | 'pkexec' | 'uac' | 'service' | 'osascript';

export interface TunStatus {
  enabled: boolean;
  elevated: boolean;
  available: boolean;
  method: TunElevationMethod;
  detail: string | null;
}

export type ProfileSourceKind = 'local' | 'subscription';

export type DownloadProxyMode = 'direct' | 'mihomo' | 'custom';

export interface DownloadProxyConfig {
  mode: DownloadProxyMode;
  customUrl: string | null;
}

export interface ProfileSubscriptionInfo {
  upload?: number | null;
  download?: number | null;
  total?: number | null;
  expire?: number | null;
}

export interface ProfileMeta {
  id: string;
  name: string;
  source: ProfileSourceKind;
  url: string | null;
  headers: Record<string, string>;
  downloadProxy: DownloadProxyConfig;
  updatedAt: string;
  active: boolean;
  byteSize: number;
  subscriptionInfo?: ProfileSubscriptionInfo | null;
  updateIntervalHours?: number | null;
  autoUpdate?: boolean;
}

export interface CreateSubscriptionProfileInput {
  name: string;
  url: string;
  headers: Record<string, string>;
  downloadProxy: DownloadProxyConfig;
  activate?: boolean;
  autoUpdate?: boolean;
  updateIntervalHours?: number | null;
}

export interface ImportLocalProfileInput {
  name: string;
  filePath?: string;
  content?: string;
  activate?: boolean;
}

export interface UpdateProfileInput {
  id: string;
  name?: string;
  url?: string | null;
  headers?: Record<string, string>;
  downloadProxy?: DownloadProxyConfig;
  updateIntervalHours?: number | null;
  autoUpdate?: boolean;
}

export type ProfileProgressStage =
  | 'connecting'
  | 'downloading'
  | 'validating'
  | 'compiling'
  | 'reloading'
  | 'done'
  | 'error';

export interface ProfileProgressEvent {
  profileId: string | null;
  stage: ProfileProgressStage;
  downloadedBytes: number;
  totalBytes: number | null;
  message: string | null;
}

export type GeoDataPreset = 'profile' | 'metacubex-github' | 'metacubex-jsdelivr' | 'loyalsoldier' | 'custom';

export interface GeoSourceConfig {
  preset: GeoDataPreset;
  geoipUrl: string | null;
  geositeUrl: string | null;
  mmdbUrl: string | null;
  asnUrl: string | null;
}

export type ThemeMode = 'system' | 'light' | 'dark';
export type AppLanguage = 'system' | 'en' | 'zh';
export type ProxyLayoutMode = 'auto' | 'list' | 'grid';
export type ProxyViewMode = 'tab' | 'list';
export type ProxyCardDensity = 'comfortable' | 'standard' | 'minimal';

export interface WindowGeometry {
  width: number;
  height: number;
  x?: number | null;
  y?: number | null;
  maximized: boolean;
}

export interface WebDavConfig {
  url: string;
  username: string;
  password: string;
  fileName: string;
}

export interface ConfigOverrides {
  prependRules: string[];
  appendRules: string[];
  tunStack?: string | null;
  customYaml?: string | null;
  bypassPrivateRoute?: boolean;
  unifiedDelay?: boolean | null;
  tcpConcurrent?: boolean | null;
  findProcessMode?: string | null;
  globalClientFingerprint?: string | null;
  snifferEnabled?: boolean | null;
  dnsEnhancedMode?: string | null;
  dnsNameservers?: string[];
  dnsFallback?: string[];
  fakeIpFilter?: string[];
  snifferSkipDomain?: string[];
}

export interface OutboundIpInfo {
  ip: string;
  country?: string | null;
  org?: string | null;
  latencyMs: number;
}

export interface CompiledProfilePreview {
  yaml: string;
  proxyPort: number;
  controllerUrl: string;
  tunEnabled: boolean;
  rulesCount: number;
  proxiesCount: number;
  groupsCount: number;
}

export interface ConnectivityTargetResult {
  name: string;
  url: string;
  ok: boolean;
  status?: number | null;
  latencyMs?: number | null;
  error?: string | null;
}

export interface ResourceFileInfo {
  name: string;
  path: string;
  exists: boolean;
  byteSize: number;
  modifiedAt?: string | null;
}

export interface DeepLinkImportPayload {
  url: string;
  name?: string | null;
  rawLink: string;
}

export interface AppSettings {
  fillCompatibleDefaults: boolean;
  coreBinaryOverride: string | null;
  autoStartCore: boolean;
  autoStartApp: boolean;
  minimizeToTray: boolean;
  lightweightMode: boolean;
  lightweightModeDelaySecs: number;
  silentStart: boolean;
  autoUpdateProfiles: boolean;
  systemProxyBypass: string;
  systemProxyMode: 'manual' | 'pac';
  pacScript?: string | null;
  geoSource: GeoSourceConfig;
  manualController: ControllerConfig | null;
  proxyLayout: ProxyLayoutMode;
  proxyViewMode: ProxyViewMode;
  proxyCardDensity: ProxyCardDensity;
  foldGroups: boolean;
  foldRelays: boolean;
  allowDirectLanding: boolean;
  testUrl: string;
  testTimeoutMs: number;
  autoCloseConnections: boolean;
  themeMode: ThemeMode;
  pureBlack: boolean;
  accentPreset: string;
  customAccentHex: string | null;
  language: AppLanguage;
  tunEnabled?: boolean | null;
  windowGeometry?: WindowGeometry | null;
  configOverrides: ConfigOverrides;
  webdav?: WebDavConfig;
}

export interface LogTailResult {
  lines: string[];
  path: string;
}

export interface CoreStatusEvent {
  status: CoreStatus;
}

export interface CoreLogLineEvent {
  line: string;
}

export const TAURI_EVENTS = {
  CORE_STATUS_CHANGED: 'core-status-changed',
  PROFILE_PROGRESS: 'profile-progress',
  PROFILES_UPDATED: 'profiles-updated',
  PROXIES_UPDATED: 'proxies-updated',
  CORE_LOG_LINE: 'core-log-line',
  SYSTEM_PROXY_CHANGED: 'system-proxy-changed',
  TUN_STATUS_CHANGED: 'tun-status-changed',
  DEEP_LINK_IMPORT: 'deep-link-import',
  OUTBOUND_MODE_CHANGED: 'outbound-mode-changed',
  TRAY_COPY_PROXY_ENV: 'tray-copy-proxy-env',
} as const;
