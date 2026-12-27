import { atom, useAtom, useAtomValue, useSetAtom } from 'jotai';
import { useEffect, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { downloadAtom, releaseAtom } from '~/app/useCoreRelease';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  apiConfigAtom,
  attempt,
  coreStatusAtom,
  coreUpdateAtom,
  notify,
  outboundModeAtom,
  platformInfoAtom,
  systemProxyStatusAtom,
  tunStatusAtom,
  type OutboundMode,
} from '~/store/app';
import type { CoreStatus } from '~/types/ipc';

const busyAtom = atom(false);

export function useCore() {
  const { t } = useI18n();
  const [busy, setBusy] = useAtom(busyAtom);
  const [status, setStatus] = useAtom(coreStatusAtom);
  const [proxy, setProxy] = useAtom(systemProxyStatusAtom);
  const [tun, setTun] = useAtom(tunStatusAtom);
  const [mode, setModeValue] = useAtom(outboundModeAtom);
  const api = useAtomValue(apiConfigAtom);
  const platform = useAtomValue(platformInfoAtom)?.platform;
  const setTab = useSetAtom(activeTabAtom);
  const setUpdate = useSetAtom(coreUpdateAtom);
  const setRelease = useSetAtom(releaseAtom);
  const setDownload = useSetAtom(downloadAtom);
  const running = status.state === 'running';

  const guarded = async (action: () => Promise<void>) => {
    if (busy) return;
    setBusy(true);
    try {
      await action();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const launch = (action: () => Promise<CoreStatus>) =>
    guarded(async () => {
      try {
        setStatus(await action());
      } catch (err) {
        const next = await tauriApi.getCoreStatus();
        setStatus(next);
        if (next.state !== 'error') throw err;
        setTab('overview');
      }
    });

  return {
    busy: busy || status.state === 'starting' || status.state === 'stopping',
    status,
    running,
    proxy,
    tun,
    mode,
    start: () => launch(tauriApi.startCore),
    stop: () => launch(tauriApi.stopCore),
    restart: () => launch(tauriApi.restartCore),
    updateCore: () =>
      guarded(async () => {
        setStatus(await tauriApi.updateCore());
        setUpdate(await tauriApi.getCoreUpdate());
        setTun(await tauriApi.getTunStatus());
        notify(t('Core updated'), 'success');
      }),
    /** Downloads the newest core, or goes back to the one of the app. */
    changeCore: (download: boolean) =>
      guarded(async () => {
        try {
          setStatus(await tauriApi.changeCore(download));
        } finally {
          setDownload(null);
          setUpdate(await tauriApi.getCoreUpdate());
          setTun(await tauriApi.getTunStatus());
        }
        setRelease(null);
        notify(t('Core updated'), 'success');
      }),
    startWithoutTun: () =>
      launch(async () => {
        setTun(await tauriApi.setTunEnabled(false));
        return tauriApi.startCore();
      }),
    setProxy: (on: boolean) => guarded(async () => setProxy(await tauriApi.setSystemProxy(on))),
    setTun: (on: boolean) => guarded(async () => setTun(await tauriApi.setTunEnabled(on))),
    setMode: async (next: OutboundMode) => {
      const previous = mode;
      setModeValue(next);
      if (!running) return;
      const ok = await attempt(async () => {
        await caliboxApi.patchConfigs(api, { mode: next });
        await tauriApi.syncOutboundMode(next);
        return true;
      });
      if (!ok) setModeValue(previous);
    },
    canAuthorize: tun.supported && (platform === 'windows' || platform === 'linux'),
    authorize: () =>
      guarded(async () => {
        const next = await tauriApi.prepareTunPrivilege();
        setTun(next);
        if (!next.privilegeReady) throw new Error(next.hint);
        if (running) setStatus(await tauriApi.restartCore());
        notify(t('Authorized'), 'success');
      }),
  };
}

export function useRefresh(load: () => unknown) {
  const latest = useRef(load);
  latest.current = load;
  useEffect(() => {
    const run = () => void latest.current();
    window.addEventListener('calibox:refresh', run);
    return () => window.removeEventListener('calibox:refresh', run);
  }, []);
}

export function useDocumentVisible(): boolean {
  const [visible, setVisible] = useState(
    () => typeof document === 'undefined' || document.visibilityState !== 'hidden',
  );
  useEffect(() => {
    if (typeof document === 'undefined') return;
    const sync = () => setVisible(document.visibilityState !== 'hidden');
    sync();
    document.addEventListener('visibilitychange', sync);
    return () => document.removeEventListener('visibilitychange', sync);
  }, []);
  return visible;
}
