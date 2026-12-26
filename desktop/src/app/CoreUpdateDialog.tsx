import { useAtom } from 'jotai';
import { AnimatePresence } from 'motion/react';
import { useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { useCore } from '~/app/useCore';
import { Button, KeyValue, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { coreUpdateAtom } from '~/store/app';

export function CoreUpdateDialog() {
  const { tr } = useI18n();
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
          title={tr('内核有更新', 'Core update available')}
          onClose={() => !busy && setOpen(false)}
          footer={
            <>
              <Button disabled={busy} onClick={() => setOpen(false)}>
                {tr('稍后', 'Later')}
              </Button>
              <Button kind="primary" disabled={busy} onClick={() => void updateCore()}>
                {busy ? tr('请稍候…', 'Please wait…') : tr('立即更新', 'Update now')}
              </Button>
            </>
          }
        >
          <p>
            {tr('这个版本的应用带有新的内核。', 'This version of the app comes with a new core.')}
            {update.needsPassword && tr('更新时需要输入一次密码。', ' Updating asks for your password once.')}
            {running && tr('内核会重新启动，现有连接会断开。', ' The core restarts and open connections close.')}
          </p>
          <KeyValue label={tr('正在使用', 'In use')}>{update.current}</KeyValue>
          <KeyValue label={tr('应用自带', 'Included in the app')}>{update.bundled}</KeyValue>
        </Modal>
      )}
    </AnimatePresence>
  );
}
