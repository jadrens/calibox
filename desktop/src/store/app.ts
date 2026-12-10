import { atom, getDefaultStore, useAtomValue } from 'jotai';
import { useMemo } from 'react';
import { MihomoClient } from '~/api/mihomo';
import type {
  AppSettings,
  ControllerConfig,
  CoreStatus,
  SystemProxyStatus,
  TunStatus,
} from '~/types/ipc';

export type AppTab =
  | 'overview'
  | 'proxies'
  | 'rules'
  | 'profiles'
  | 'connections'
  | 'logs'
  | 'settings';

export type ToastKind = 'info' | 'success' | 'error';

export interface ToastItem {
  id: number;
  message: string;
  kind: ToastKind;
}

export const DEFAULT_APP_SETTINGS: AppSettings = {
  fillCompatibleDefaults: true,
  coreBinaryOverride: null,
  autoStartCore: false,
  autoStartApp: false,
  minimizeToTray: true,
  lightweightMode: false,
  lightweightModeDelaySecs: 0,
  silentStart: false,
  autoUpdateProfiles: true,
  systemProxyBypass: 'localhost,127.0.0.1,::1,10.0.0.0/8,172.16.0.0/12,192.168.0.0/16',
  systemProxyMode: 'manual',
  pacScript: null,
  geoSource: {
    preset: 'profile',
    geoipUrl: null,
    geositeUrl: null,
    mmdbUrl: null,
    asnUrl: null,
  },
  manualController: null,
  proxyLayout: 'auto',
  proxyViewMode: 'tab',
  proxyCardDensity: 'standard',
  foldGroups: true,
  foldRelays: true,
  allowDirectLanding: false,
  testUrl: 'https://www.gstatic.com/generate_204',
  testTimeoutMs: 5000,
  autoCloseConnections: true,
  themeMode: 'system',
  pureBlack: false,
  accentPreset: 'calibox',
  customAccentHex: null,
  language: 'system',
  tunEnabled: null,
  windowGeometry: null,
  configOverrides: {
    prependRules: [],
    appendRules: [],
    tunStack: null,
    customYaml: null,
    bypassPrivateRoute: false,
    unifiedDelay: null,
    tcpConcurrent: null,
    findProcessMode: null,
    globalClientFingerprint: null,
    snifferEnabled: null,
    dnsEnhancedMode: null,
    dnsNameservers: [],
    dnsFallback: [],
    fakeIpFilter: [],
    snifferSkipDomain: [],
  },
  webdav: {
    url: '',
    username: '',
    password: '',
    fileName: 'calibox-backup.json',
  },
};

export const DEFAULT_CONTROLLER_CONFIG: ControllerConfig = {
  host: '127.0.0.1',
  port: 9090,
  secret: '',
  source: 'managed',
};

export const DEFAULT_CORE_STATUS: CoreStatus = {
  state: 'stopped',
  pid: null,
  version: null,
  binaryPath: null,
  startedAt: null,
  controller: DEFAULT_CONTROLLER_CONFIG,
  tunEnabled: false,
  systemProxyEnabled: false,
  error: null,
};

export const activeTabAtom = atom<AppTab>('overview');
export const appSettingsAtom = atom<AppSettings>(DEFAULT_APP_SETTINGS);
export const coreStatusAtom = atom<CoreStatus>(DEFAULT_CORE_STATUS);
export const systemProxyStatusAtom = atom<SystemProxyStatus>({
  enabled: false,
  host: '127.0.0.1',
  port: 7890,
  bypass: DEFAULT_APP_SETTINGS.systemProxyBypass,
});
export const tunStatusAtom = atom<TunStatus>({
  enabled: false,
  elevated: false,
  available: true,
  method: 'none',
  detail: null,
});

export const controllerConfigAtom = atom<ControllerConfig>((get) => {
  const settings = get(appSettingsAtom);
  if (settings.manualController && settings.manualController.port > 0) {
    return settings.manualController;
  }
  return get(coreStatusAtom).controller ?? DEFAULT_CONTROLLER_CONFIG;
});

export const toastsAtom = atom<ToastItem[]>([]);

let nextToastId = 1;

export function notify(message: string, kind: ToastKind = 'info'): void {
  const store = getDefaultStore();
  const id = nextToastId++;
  store.set(toastsAtom, (prev) => [...prev.slice(-4), { id, message, kind }]);
  window.setTimeout(() => {
    store.set(toastsAtom, (prev) => prev.filter((item) => item.id !== id));
  }, 3400);
}

export function dismissToast(id: number): void {
  const store = getDefaultStore();
  store.set(toastsAtom, (prev) => prev.filter((item) => item.id !== id));
}

export function useMihomoClient(): MihomoClient {
  const controller = useAtomValue(controllerConfigAtom);
  return useMemo(
    () =>
      new MihomoClient({
        host: controller.host,
        port: controller.port,
        secret: controller.secret,
      }),
    [controller.host, controller.port, controller.secret]
  );
}
