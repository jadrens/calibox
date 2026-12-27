import { useAtom } from 'jotai';
import { AnimatePresence } from 'motion/react';
import { useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { useCore } from '~/app/useCore';
import { Button, KeyValue, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { coreUpdateAtom } from '~/store/app';

export function CoreUpdateDialog() {
  const { t } = useI18n();
  const { busy, running, status, updateCore } = useCore();
  const [update, setUpdate] = useAtom(coreUpdateAtom);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    void tauriApi
      .getCoreUpdate()
      .then((next) => {
        setUpdate(next);
        if (next && !next.asked) setOpen(true);
      })
      .catch(() => {});
  }, [status.pid, setUpdate]);

  return (
    <AnimatePresence>
      {open && update && (
        <Modal
          title={t('Core update available')}
          onClose={() => !busy && setOpen(false)}
          footer={
            <>
              <Button disabled={busy} onClick={() => setOpen(false)}>
                {t('Later')}
              </Button>
              <Button kind="primary" disabled={busy} onClick={() => void updateCore()}>
                {busy ? t('Please wait…') : t('Update now')}
              </Button>
            </>
          }
        >
          <p>
            {t('This version of the app comes with a new core.')}
            {update.needsPassword && t(' Updating asks for your password once.')}
            {running && t(' The core restarts and open connections close.')}
          </p>
          <KeyValue label={t('In use')}>{update.current}</KeyValue>
          <KeyValue label={t('Included in the app')}>{update.bundled}</KeyValue>
        </Modal>
      )}
    </AnimatePresence>
  );
}
