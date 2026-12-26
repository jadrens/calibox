import { useAtom } from 'jotai';
import { useCallback } from 'react';
import { tauriApi } from '~/api/tauri';
import { appSettingsAtom, attempt } from '~/store/app';
import type { AppSettings } from '~/types/ipc';

export function useSettings() {
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const update = useCallback(
    (patch: Partial<AppSettings>, done?: string) =>
      attempt(async () => {
        const next = { ...settings, ...patch };
        setSettings(next);
        try {
          setSettings(await tauriApi.updateAppSettings(next));
        } catch (err) {
          setSettings(settings);
          throw err;
        }
      }, done),
    [settings, setSettings],
  );
  return { settings, update };
}
