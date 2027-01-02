import { atom, getDefaultStore } from 'jotai';
import type { CaliboxApiConfig, LogEntry, MemorySample, RuntimeWarning, TrafficSample } from '~/types/calibox';
import type {
  AppSettings,
  ControllerConfig,
  CoreStatus,
  CoreUpdate,
  DeepLinkImportPayload,
  GeodataDownload,
  PlatformInfo,
  ProfileMeta,
  SystemProxyStatus,
  TunStatus,
} from '~/types/ipc';

export type AppTab =
  | 'overview'
  | 'proxies'
  | 'profiles'
  | 'rules'
  | 'connections'
  | 'capture'
  | 'stats'
  | 'logs'
  | 'settings';

export type OutboundMode = 'rule' | 'global' | 'direct';

export interface ConfirmRequest {
  title: string;
  body: string;
  action: string;
  run: () => unknown;
}

export interface ToastLink {
  label: string;
  open: () => unknown;
}

export interface ToastItem {
  id: string;
  message: string;
  tone: 'info' | 'success' | 'error';
  link?: ToastLink;
}

export const DEFAULT_SETTINGS: AppSettings = {
  language: 'system',
  themeMode: 'system',
  accentPreset: 'calibox',
  pureBlack: false,
  customAccentHex: null,
  startCoreOnLaunch: false,
  closeAction: 'light',
  autoUpdateProfiles: true,
  autoConvertClashProfiles: true,
  showRegionFlags: true,
  foldRelayNodes: true,
  trafficHistory: null,
  coreBinaryPath: null,
  checkCoreUpdates: true,
  captureConnectionSize: null,
  nodeMinWidth: 175,
  delayTestUrl: 'https://www.gstatic.com/generate_204',
  controllerHost: '127.0.0.1',
  controllerPort: 9090,
  controllerSecret: '',
  protectApi: true,
  manualController: null,
  systemProxyEnabled: false,
  systemProxyMode: 'manual',
  systemProxyBypass: 'localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16',
  pacScript: null,
  tunEnabled: null,
  allowLan: false,
  geoipUrl: null,
  geositeUrl: null,
  configOverrides: {
    prependRules: [],
    appendRules: [],
    tunStack: null,
    tunDevice: null,
    tunMtu: null,
    tunStrictRoute: null,
    tunAutoRedirect: null,
    bypassPrivateRoute: false,
    unifiedDelay: null,
    findProcessMode: null,
    snifferEnabled: null,
    dnsMode: null,
    dnsIpv6: null,
    persistRuntimeConfig: null,
    onUnprivileged: null,
    customYaml: null,
  },
  windowGeometry: null,
  webdav: {
    url: '',
    username: '',
    password: '',
    fileName: 'calibox-backup.json',
  },
  autoBackgroundProbe: false,
  backgroundProbeIntervalMins: 15,
  networkSwitchRules: [],
};

export const DEFAULT_CORE_STATUS: CoreStatus = {
  state: 'stopped',
  pid: null,
  binaryPath: null,
  version: null,
  uptimeSecs: 0,
  startedAt: null,
  activeProfileId: null,
  activeProfileName: null,
  controller: { host: '127.0.0.1', port: 9090, secret: '', useTls: false, source: 'profile' },
  proxyPort: 7890,
  tunEnabled: false,
  error: null,
};

export const activeTabAtom = atom<AppTab>('overview');
export const appSettingsAtom = atom<AppSettings>(DEFAULT_SETTINGS);
export const showRegionFlagsAtom = atom((get) => get(appSettingsAtom).showRegionFlags);
export const foldRelayNodesAtom = atom((get) => get(appSettingsAtom).foldRelayNodes);
export const checkCoreUpdatesAtom = atom((get) => get(appSettingsAtom).checkCoreUpdates);
export const darkThemeAtom = atom(false);
export type SettingsSection = 'general' | 'network' | 'core' | 'backup' | 'appearance';
export const settingsSectionAtom = atom<SettingsSection>('general');
export const coreUpdateAtom = atom<CoreUpdate | null>(null);
export const coreStatusAtom = atom<CoreStatus>(DEFAULT_CORE_STATUS);
export const outboundModeAtom = atom<OutboundMode>('rule');
export const platformInfoAtom = atom<PlatformInfo | null>(null);
export const pendingDeepLinkQueueAtom = atom<DeepLinkImportPayload[]>([]);

export const systemProxyStatusAtom = atom<SystemProxyStatus>({
  enabled: false,
  active: false,
  host: '127.0.0.1',
  port: 7890,
  mode: 'manual',
  pacUrl: null,
  bypass: '',
  managed: false,
});

export const tunStatusAtom = atom<TunStatus>({
  enabled: false,
  supported: true,
  privilegeReady: false,
  serviceInstalled: false,
  stack: 'mixed',
  device: 'calibox0',
  capabilities: [],
  hint: '',
});

let cachedController: ControllerConfig = DEFAULT_CORE_STATUS.controller;

export const controllerConfigAtom = atom<ControllerConfig>((get) => {
  const next = get(coreStatusAtom).controller;
  if (
    cachedController.host === next.host &&
    cachedController.port === next.port &&
    cachedController.secret === next.secret &&
    cachedController.useTls === next.useTls &&
    cachedController.source === next.source
  ) {
    return cachedController;
  }
  cachedController = next;
  return cachedController;
});

let cachedApiConfig: CaliboxApiConfig = { baseURL: 'http://127.0.0.1:9090', secret: '' };

export const apiConfigAtom = atom<CaliboxApiConfig>((get) => {
  const c = get(controllerConfigAtom);
  const scheme = c.useTls ? 'https' : 'http';
  const host = c.host.includes(':') && !c.host.startsWith('[') ? `[${c.host}]` : c.host;
  const baseURL = `${scheme}://${host}:${c.port}`;
  const secret = c.secret;
  if (cachedApiConfig.baseURL === baseURL && cachedApiConfig.secret === secret) {
    return cachedApiConfig;
  }
  cachedApiConfig = { baseURL, secret };
  return cachedApiConfig;
});

export const trafficHistoryAtom = atom<TrafficSample[]>([]);
export const memorySampleAtom = atom<MemorySample>({ inuse: 0, oslimit: 0 });
export const warningsAtom = atom<RuntimeWarning[]>([]);
export const profilesAtom = atom<ProfileMeta[] | null>(null);
export const logEntriesAtom = atom<LogEntry[]>([]);
export const logLevelAtom = atom('info');
export const logPausedAtom = atom(false);
export const logLiveActiveAtom = atom(true);
export const logGapNoticeAtom = atom(false);
export const confirmAtom = atom<ConfirmRequest | null>(null);
export const captureActiveAtom = atom<boolean>(false);
export const toastsAtom = atom<ToastItem[]>([]);
export const geodataDownloadAtom = atom<GeodataDownload | null>(null);

/** A message that is still shown is replaced, not repeated. */
export function notify(message: string, tone: ToastItem['tone'] = 'info', duration = tone === 'error' ? 9000 : 3200, link?: ToastLink): void {
  const store = getDefaultStore();
  const id = `${Date.now()}-${Math.random().toString(16).slice(2, 7)}`;
  store.set(toastsAtom, (prev) => [...prev.filter((item) => item.message !== message || item.tone !== tone).slice(-4), { id, message, tone, link }]);
  window.setTimeout(() => {
    store.set(toastsAtom, (prev) => prev.filter((item) => item.id !== id));
  }, duration);
}

export function dismissToast(id: string): void {
  getDefaultStore().set(toastsAtom, (prev) => prev.filter((item) => item.id !== id));
}

export function askConfirm(request: ConfirmRequest): void {
  getDefaultStore().set(confirmAtom, request);
}

export async function attempt<T>(action: () => Promise<T>, done?: string): Promise<T | undefined> {
  try {
    const value = await action();
    if (done) notify(done, 'success');
    return value;
  } catch (err) {
    notify(err instanceof Error ? err.message : String(err), 'error');
    return undefined;
  }
}

export function refreshAll(): void {
  window.dispatchEvent(new CustomEvent('calibox:refresh'));
}
