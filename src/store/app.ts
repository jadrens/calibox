import { atom, getDefaultStore } from 'jotai';
import type { CaliboxApiConfig, MemorySample, RuntimeWarning, TrafficSample } from '~/types/calibox';
import type {
  AppSettings,
  ControllerConfig,
  CoreStatus,
  DeepLinkImportPayload,
  PlatformInfo,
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
  | 'users'
  | 'logs'
  | 'settings';

export type OutboundMode = 'rule' | 'global' | 'direct';

export interface ToastItem {
  id: string;
  message: string;
  tone: 'info' | 'success' | 'error';
}

export const DEFAULT_SETTINGS: AppSettings = {
  language: 'zh-CN',
  themeMode: 'system',
  accentPreset: 'calibox',
  pureBlack: false,
  customAccentHex: null,
  startCoreOnLaunch: false,
  minimizeToTray: true,
  autoUpdateProfiles: true,
  autoConvertClashProfiles: true,
  coreBinaryPath: null,
  controllerHost: '127.0.0.1',
  controllerPort: 9090,
  controllerSecret: '',
  manualController: null,
  systemProxyEnabled: false,
  systemProxyMode: 'manual',
  systemProxyBypass: 'localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16',
  pacScript: null,
  tunEnabled: null,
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
export const captureActiveAtom = atom<boolean>(false);
export const toastsAtom = atom<ToastItem[]>([]);

export function notify(message: string, tone: ToastItem['tone'] = 'info'): void {
  const store = getDefaultStore();
  const id = `${Date.now()}-${Math.random().toString(16).slice(2, 7)}`;
  store.set(toastsAtom, (prev) => [...prev.slice(-4), { id, message, tone }]);
  window.setTimeout(() => {
    store.set(toastsAtom, (prev) => prev.filter((item) => item.id !== id));
  }, tone === 'error' ? 9000 : 3200);
}
