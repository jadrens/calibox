import { useAtomValue, useSetAtom } from 'jotai';
import { AnimatePresence } from 'motion/react';
import { useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { attempt, coreStatusAtom, platformInfoAtom, tunStatusAtom } from '~/store/app';
import type { TunPrivilegeRequest } from '~/types/ipc';

export function TunDialog() {
  const { tr } = useI18n();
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
      title={tr('TUN 需要管理员授权', 'TUN needs administrator approval')}
      onClose={() => !busy && setRequest(null)}
      footer={
        <>
          <Button disabled={busy} onClick={() => setRequest(null)}>
            {tr('取消', 'Cancel')}
          </Button>
          {start && (
            <Button disabled={busy} onClick={() => void run(withoutTun)}>
              {tr('关闭 TUN 并启动', 'Turn TUN off and start')}
            </Button>
          )}
          <Button kind="primary" disabled={busy} onClick={() => void run(authorize)}>
            {busy
              ? tr('请稍候…', 'Please wait…')
              : start
                ? tr('授权并启动', 'Authorize and start')
                : tr('授权并开启', 'Authorize and turn on')}
          </Button>
        </>
      }
    >
      <p>
        {windows
          ? tr(
              'TUN 用虚拟网卡接管全部流量。授权后会安装一个后台服务来运行内核，只需授权一次，内核更新后要再授权。',
              'TUN routes all traffic through a virtual adapter. Approving installs a background service that runs the core. You approve once, and again after a core update.',
            )
          : tr(
              'TUN 用虚拟网卡接管全部流量。授权后内核会获得管理网络的权限，只需输入一次密码，内核更新后要再授权。',
              'TUN routes all traffic through a virtual adapter. Approving lets the core manage the network. You enter your password once, and again after a core update.',
            )}
      </p>
    </Modal>}
    </AnimatePresence>
  );
}
