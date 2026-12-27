import { atom, useAtom, useAtomValue, useSetAtom } from 'jotai';
import { useCallback, useEffect } from 'react';
import { tauriApi } from '~/api/tauri';
import { useI18n } from '~/i18n';
import { activeTabAtom, attempt, checkCoreUpdatesAtom, coreUpdateAtom, notify, settingsSectionAtom } from '~/store/app';
import type { CoreRelease } from '~/types/ipc';

const DAY = 24 * 3600_000;
const LAST_CHECK = 'calibox:core-check';

export const releaseAtom = atom<CoreRelease | null>(null);
const checkingAtom = atom(false);
export const downloadAtom = atom<number | null>(null);

export function useCoreRelease() {
  const { t } = useI18n();
  const [release, setRelease] = useAtom(releaseAtom);
  const [checking, setChecking] = useAtom(checkingAtom);
  const [download, setDownload] = useAtom(downloadAtom);
  const check = useCallback(async () => {
    setChecking(true);
    await attempt(async () => {
      const found = await tauriApi.checkCoreRelease();
      setRelease(found);
      if (!found) notify(t('The core is up to date'), 'success');
    });
    setChecking(false);
  }, [setChecking, setRelease, t]);
  return { release, setRelease, checking, check, download, setDownload };
}

/** Looks for a new core once a day while the window is open. */
export function useCoreReleaseCheck() {
  const { t } = useI18n();
  const enabled = useAtomValue(checkCoreUpdatesAtom);
  const setRelease = useSetAtom(releaseAtom);
  const setDownload = useSetAtom(downloadAtom);
  const setTab = useSetAtom(activeTabAtom);
  const setSection = useSetAtom(settingsSectionAtom);
  const bundled = useAtomValue(coreUpdateAtom);

  useEffect(() => {
    const stop = tauriApi.onCoreDownload(setDownload);
    return () => void stop.then((off) => off(), () => {});
  }, [setDownload]);

  useEffect(() => {
    if (!enabled || bundled) return;
    const run = async () => {
      if (Date.now() - Number(localStorage.getItem(LAST_CHECK)) < DAY) return;
      const found = await tauriApi.checkCoreRelease();
      localStorage.setItem(LAST_CHECK, String(Date.now()));
      setRelease(found);
      if (!found) return;
      notify(t('Core {0} is available', found.version), 'info', 15_000, {
        label: t('Show'),
        open: () => {
          setSection('core');
          setTab('settings');
        },
      });
    };
    // The core may still be starting, and it can be the only way to the internet.
    const quietly = () => void run().catch(() => {});
    const first = setTimeout(quietly, 20_000);
    const timer = setInterval(quietly, 3600_000);
    return () => {
      clearTimeout(first);
      clearInterval(timer);
    };
  }, [enabled, bundled, setRelease, setSection, setTab, t]);
}
