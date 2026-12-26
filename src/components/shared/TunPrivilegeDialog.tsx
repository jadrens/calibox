import { useAtomValue, useSetAtom } from 'jotai';
import { useCallback, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Modal } from '~/components/shared';
import { useI18n } from '~/i18n';
import { coreStatusAtom, notify, platformInfoAtom, tunStatusAtom } from '~/store/app';
import type { TunPrivilegeRequest } from '~/types/ipc';

export function TunPrivilegeDialog() {
  const { isZh } = useI18n();
  const isRunning = useAtomValue(coreStatusAtom).state === 'running';
  const isWindows = useAtomValue(platformInfoAtom)?.platform === 'windows';
  const setCoreStatus = useSetAtom(coreStatusAtom);
  const setTunStatus = useSetAtom(tunStatusAtom);
  const [request, setRequest] = useState<TunPrivilegeRequest | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let disposed = false;
    let unlisten: (() => void) | undefined;
    const take = () => {
      void tauriApi
        .takeTunPrivilegeRequest()
        .then((next) => {
          if (!disposed && next) setRequest(next);
        })
        .catch(() => {});
    };
    void tauriApi
      .onTunPrivilegeRequired(take)
      .then((u) => {
        if (disposed) u();
        else unlisten = u;
        take();
      })
      .catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  const close = useCallback(() => {
    if (!busy) setRequest(null);
  }, [busy]);

  if (!request) return null;

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
      setRequest(null);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const launch = async () => {
    setRequest(null);
    setCoreStatus(isRunning ? await tauriApi.restartCore() : await tauriApi.startCore());
  };

  const authorize = () =>
    run(async () => {
      const status = await tauriApi.prepareTunPrivilege();
      setTunStatus(status);
      if (!status.privilegeReady) throw new Error(status.hint);
      if (request === 'enable') setTunStatus(await tauriApi.setTunEnabled(true));
      if (request === 'start' || isRunning) await launch();
    });

  const startWithoutTun = () =>
    run(async () => {
      setTunStatus(await tauriApi.setTunEnabled(false));
      await launch();
    });

  return (
    <Modal
      title={isZh ? 'TUN 需要管理员授权' : 'TUN needs administrator approval'}
      onClose={close}
      footer={
        <>
          <Button variant="outline" disabled={busy} onClick={close}>
            {isZh ? '取消' : 'Cancel'}
          </Button>
          {request === 'start' && (
            <Button variant="outline" disabled={busy} onClick={() => void startWithoutTun()}>
              {isZh ? '关闭 TUN 并启动' : 'Turn TUN off and start'}
            </Button>
          )}
          <Button variant="primary" disabled={busy} onClick={() => void authorize()}>
            {busy
              ? isZh
                ? '请稍候…'
                : 'Please wait…'
              : request === 'start'
                ? isZh
                  ? '授权并启动'
                  : 'Authorize and start'
                : isZh
                  ? '授权并开启'
                  : 'Authorize and turn on'}
          </Button>
        </>
      }
    >
      <p style={{ margin: 0, fontSize: 13, lineHeight: 1.7, color: 'var(--text-muted)' }}>
        {isWindows
          ? isZh
            ? 'TUN 用虚拟网卡接管全部流量。授权后会安装一个后台服务来运行内核，只需授权一次，内核更新后要再授权。'
            : 'TUN routes all traffic through a virtual adapter. Approving installs a background service that runs the core. You approve once, and again after a core update.'
          : isZh
            ? 'TUN 用虚拟网卡接管全部流量。授权后内核会获得管理网络的权限，只需输入一次密码，内核更新后要再授权。'
            : 'TUN routes all traffic through a virtual adapter. Approving lets the core manage the network. You enter your password once, and again after a core update.'}
      </p>
    </Modal>
  );
}
