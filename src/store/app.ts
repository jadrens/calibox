import { atom, getDefaultStore } from 'jotai';
import type { CaliboxApiConfig, MemorySample, RuntimeWarning, TrafficSample } from '~/types/calibox';
import type { AppSettings, CoreStatus, SystemProxyStatus, TunStatus } from '~/types/ipc';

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
export const systemProxyStatusAtom = atom<SystemProxyStatus>({
  enabled: false,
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
  stack: 'mixed',
  device: 'calibox0',
  capabilities: [],
  hint: '',
});

export const controllerConfigAtom = atom((get) => get(coreStatusAtom).controller);

export const apiConfigAtom = atom<CaliboxApiConfig>((get) => {
  const c = get(controllerConfigAtom);
  const scheme = c.useTls ? 'https' : 'http';
  const host = c.host.includes(':') && !c.host.startsWith('[') ? `[${c.host}]` : c.host;
  return { baseURL: `${scheme}://${host}:${c.port}`, secret: c.secret };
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
  }, 3200);
}
