import { useAtomValue, useSetAtom } from 'jotai';
import { AnimatePresence } from 'motion/react';
import { useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { attempt, coreStatusAtom, platformInfoAtom, tunStatusAtom } from '~/store/app';
import type { TunPrivilegeRequest } from '~/types/ipc';

export function TunDialog() {
  const { t } = useI18n();
  const running = useAtomValue(coreStatusAtom).state === 'running';
  const windows = useAtomValue(platformInfoAtom)?.platform === 'windows';
  const setStatus = useSetAtom(coreStatusAtom);
  const setTun = useSetAtom(tunStatusAtom);
  const [request, setRequest] = useState<TunPrivilegeRequest | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let disposed = false;
    let unlisten: (() => void) | undefined;
    const take = () =>
      void tauriApi
        .takeTunPrivilegeRequest()
        .then((next) => !disposed && next && setRequest(next))
        .catch(() => {});
    void tauriApi
      .onTunPrivilegeRequired(take)
      .then((stop) => {
        if (disposed) stop();
        else unlisten = stop;
        take();
      })
      .catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  const start = request === 'start';

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    const ok = await attempt(async () => {
      await action();
      return true;
    });
    setBusy(false);
    if (ok) setRequest(null);
  };
  const launch = async () => {
    setRequest(null);
    setStatus(running ? await tauriApi.restartCore() : await tauriApi.startCore());
  };
  const authorize = async () => {
    const status = await tauriApi.prepareTunPrivilege();
    setTun(status);
    if (!status.privilegeReady) throw new Error(status.hint);
    if (!start) setTun(await tauriApi.setTunEnabled(true));
    if (start || running) await launch();
  };
  const withoutTun = async () => {
    setTun(await tauriApi.setTunEnabled(false));
    await launch();
  };

  return (
    <AnimatePresence>
    {request && <Modal
      title={t('TUN needs administrator approval')}
      onClose={() => !busy && setRequest(null)}
      footer={
        <>
          <Button disabled={busy} onClick={() => setRequest(null)}>
            {t('Cancel')}
          </Button>
          {start && (
            <Button disabled={busy} onClick={() => void run(withoutTun)}>
              {t('Turn TUN off and start')}
            </Button>
          )}
          <Button kind="primary" disabled={busy} onClick={() => void run(authorize)}>
            {busy
              ? t('Please wait…')
              : start
                ? t('Authorize and start')
                : t('Authorize and turn on')}
          </Button>
        </>
      }
    >
      <p>
        {windows
          ? t('TUN routes all traffic through a virtual adapter. Approving installs a background service that runs the core. You approve once, and again after a core update.')
          : t('TUN routes all traffic through a virtual adapter. Approving lets the core manage the network. You enter your password once, and again after a core update.')}
      </p>
    </Modal>}
    </AnimatePresence>
  );
}
