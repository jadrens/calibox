import { useAtom, useAtomValue } from 'jotai';
import {
  Activity,
  BarChart3,
  FileText,
  Globe,
  House,
  LogOut,
  Moon,
  Network,
  Radar,
  RotateCcw,
  Route,
  ScrollText,
  Settings,
  Sun,
} from 'lucide-react';
import { useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Menu, type MenuState, Segmented, Switch, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { activeTabAtom, appSettingsAtom, attempt, captureActiveAtom, type AppTab } from '~/store/app';
import { formatDuration } from '~/utils/format';
import { useCore } from './useCore';

export const NAV: Array<{ id: AppTab; zh: string; en: string; icon: typeof Activity }> = [
  { id: 'overview', zh: '首页', en: 'Home', icon: House },
  { id: 'proxies', zh: '节点', en: 'Nodes', icon: Globe },
  { id: 'profiles', zh: '配置', en: 'Profiles', icon: FileText },
  { id: 'connections', zh: '连接', en: 'Connections', icon: Network },
  { id: 'rules', zh: '规则', en: 'Rules', icon: Route },
  { id: 'logs', zh: '日志', en: 'Logs', icon: ScrollText },
  { id: 'stats', zh: '统计', en: 'Statistics', icon: BarChart3 },
  { id: 'capture', zh: '抓包', en: 'Capture', icon: Radar },
  { id: 'settings', zh: '设置', en: 'Settings', icon: Settings },
];

function Uptime({ startedAt }: { startedAt: string | null }) {
  const { isZh } = useI18n();
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);
  if (!startedAt) return null;
  return (
    <span className="num muted" style={{ marginLeft: 'auto', fontSize: 12, fontWeight: 400 }}>
      {formatDuration(Math.max(0, (now - Date.parse(startedAt)) / 1000), isZh)}
    </span>
  );
}

export function Sidebar() {
  const { tr } = useI18n();
  const core = useCore();
  const { status, running, busy, proxy, tun } = core;
  const [tab, setTab] = useAtom(activeTabAtom);
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const capturing = useAtomValue(captureActiveAtom);
  const [menu, setMenu] = useState<MenuState | null>(null);

  const stateText = {
    running: tr('运行中', 'Running'),
    starting: tr('正在启动', 'Starting'),
    stopping: tr('正在停止', 'Stopping'),
    error: tr('启动失败', 'Failed'),
    stopped: tr('未运行', 'Stopped'),
  }[status.state];
  const dot = status.state === 'starting' || status.state === 'stopping' ? 'busy' : status.state;
  const dark = document.documentElement.dataset.theme === 'dark';
  const pending = (on: boolean) => (on && !running ? tr('启动后生效', 'Applies on start') : null);

  const openLeaveMenu = (e: React.MouseEvent) =>
    setMenu({
      x: e.clientX,
      y: e.clientY,
      items: [
        { label: tr('隐藏到托盘', 'Hide to tray'), run: tauriApi.hideToTray },
        { label: tr('轻量模式：关闭界面，释放内存', 'Light mode: close the window, free memory'), run: tauriApi.enterLightweightMode },
        ...(running
          ? [{ label: tr('脱机模式：退出程序，内核继续运行', 'Detached mode: quit, keep the core running'), run: () => tauriApi.quitApp(true) }]
          : []),
        { label: running ? tr('退出并停止内核', 'Quit and stop the core') : tr('退出', 'Quit'), danger: true, run: () => tauriApi.quitApp(false) },
      ],
    });

  return (
    <aside className="side">
      <div className="power">
        <div className="power-state">
          <span className={`dot ${dot}`} />
          <span>{stateText}</span>
          {running && <Uptime startedAt={status.startedAt} />}
        </div>
        <div className="row">
          {running || status.state === 'stopping' ? (
            <Button disabled={busy} onClick={() => void core.stop()}>
              {tr('停止', 'Stop')}
            </Button>
          ) : (
            <Button kind="primary" disabled={busy} onClick={() => void core.start()}>
              {busy ? tr('请稍候…', 'Please wait…') : status.state === 'error' ? tr('重试', 'Retry') : tr('启动', 'Start')}
            </Button>
          )}
          {running && (
            <Button icon={tr('重启内核', 'Restart the core')} disabled={busy} onClick={() => void core.restart()}>
              <RotateCcw size={15} />
            </Button>
          )}
        </div>
      </div>

      <div className="takeover">
        <div className="toggle">
          <span>
            {tr('系统代理', 'System proxy')}
            {pending(proxy.enabled) && <small className="muted">{pending(proxy.enabled)}</small>}
          </span>
          <Switch checked={proxy.enabled} label={tr('系统代理', 'System proxy')} disabled={busy} onChange={(v) => void core.setProxy(v)} />
        </div>
        <div className="toggle">
          <span>
            TUN
            {!tun.supported ? (
              <small className="muted">{tr('这台电脑不支持', 'Not available here')}</small>
            ) : tun.enabled && !tun.privilegeReady ? (
              <small style={{ color: 'var(--warning)' }}>{tr('还没有授权', 'Not authorized yet')}</small>
            ) : (
              pending(tun.enabled) && <small className="muted">{pending(tun.enabled)}</small>
            )}
          </span>
          <Switch checked={tun.enabled} label="TUN" disabled={busy || !tun.supported} onChange={(v) => void core.setTun(v)} />
        </div>
        <div style={{ display: 'grid', marginTop: 4 }}>
          <Segmented
            value={core.mode}
            label={tr('分流模式', 'Routing mode')}
            onChange={(m) => void core.setMode(m)}
            options={[
              { value: 'rule', label: tr('规则', 'Rule') },
              { value: 'global', label: tr('全局', 'Global') },
              { value: 'direct', label: tr('直连', 'Direct') },
            ]}
          />
        </div>
      </div>

      <nav className="nav" aria-label={tr('页面', 'Pages')}>
        {NAV.map(({ id, zh, en, icon: Icon }) => (
          <button
            key={id}
            type="button"
            className={`app-nav-item ${tab === id ? 'active' : ''}`}
            aria-current={tab === id ? 'page' : undefined}
            onClick={() => setTab(id)}
          >
            <Icon size={16} />
            <span className="grow">{tr(zh, en)}</span>
            {id === 'capture' && capturing && <Tag tone="warning">{tr('进行中', 'On')}</Tag>}
          </button>
        ))}
      </nav>

      <div className="side-foot">
        <Button
          kind="quiet"
          small
          icon={dark ? tr('换成浅色', 'Use light theme') : tr('换成深色', 'Use dark theme')}
          onClick={() =>
            void attempt(async () => setSettings(await tauriApi.updateAppSettings({ ...settings, themeMode: dark ? 'light' : 'dark' })))
          }
        >
          {dark ? <Sun size={15} /> : <Moon size={15} />}
        </Button>
        <Button kind="quiet" small icon={tr('关闭或退出', 'Close or quit')} onClick={openLeaveMenu}>
          <LogOut size={15} />
        </Button>
        <span className="muted num clip" style={{ marginLeft: 'auto', fontSize: 11.5 }}>
          {status.version?.replace(/^calibox-core\s+/i, '')}
        </span>
      </div>
      {menu && <Menu menu={menu} onClose={() => setMenu(null)} />}
    </aside>
  );
}
