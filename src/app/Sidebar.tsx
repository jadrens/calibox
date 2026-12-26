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
  Power,
  Radar,
  RotateCcw,
  Route,
  ScrollText,
  Settings,
  Sun,
  Waypoints,
} from 'lucide-react';
import { motion } from 'motion/react';
import { type ReactNode, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Menu, type MenuState, Segmented, Spinner, Tag } from '~/components/ui';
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
  return formatDuration(Math.max(0, (now - Date.parse(startedAt)) / 1000), isZh);
}

function Tile({ on, icon, label, hint, disabled, onChange }: {
  on: boolean;
  icon: ReactNode;
  label: string;
  hint: string;
  disabled: boolean;
  onChange: (next: boolean) => void;
}) {
  return (
    <button type="button" role="switch" className="tile" aria-checked={on} aria-label={label} disabled={disabled} onClick={() => onChange(!on)}>
      {icon}
      <span className="clip">{label}</span>
      <small className="clip">{hint}</small>
    </button>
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
  const action = running ? tr('停止', 'Stop') : status.state === 'error' ? tr('点这里重试', 'Click to retry') : tr('点这里启动', 'Click to start');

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
      <div className={`power ${dot}`}>
        <button
          type="button"
          className="power-button"
          disabled={busy}
          title={action}
          aria-label={action}
          onClick={() => void (running ? core.stop() : core.start())}
        >
          {busy ? <Spinner /> : <Power size={22} strokeWidth={2.4} />}
        </button>
        <div className="grow">
          <b className="clip">{stateText}</b>
          <small className="num clip">{running ? <Uptime startedAt={status.startedAt} /> : !busy && action}</small>
        </div>
        {running && (
          <Button kind="quiet" icon={tr('重启内核', 'Restart the core')} disabled={busy} onClick={() => void core.restart()}>
            <RotateCcw size={16} />
          </Button>
        )}
      </div>

      <div className="tiles">
        <Tile
          on={proxy.enabled}
          icon={<Globe size={18} />}
          label={tr('系统代理', 'Proxy')}
          hint={proxy.enabled ? (running ? tr('已开启', 'On') : tr('启动后生效', 'On after start')) : tr('已关闭', 'Off')}
          disabled={busy}
          onChange={(v) => void core.setProxy(v)}
        />
        <Tile
          on={tun.enabled}
          icon={<Waypoints size={18} />}
          label="TUN"
          hint={
            !tun.supported
              ? tr('不支持', 'Unavailable')
              : tun.enabled && !tun.privilegeReady
                ? tr('还没有授权', 'Not authorized')
                : tun.enabled
                  ? running
                    ? tr('已开启', 'On')
                    : tr('启动后生效', 'On after start')
                  : tr('已关闭', 'Off')
          }
          disabled={busy || !tun.supported}
          onChange={(v) => void core.setTun(v)}
        />
      </div>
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

      <nav className="nav" aria-label={tr('页面', 'Pages')}>
        {NAV.map(({ id, zh, en, icon: Icon }) => (
          <button
            key={id}
            type="button"
            className={`app-nav-item ${tab === id ? 'active' : ''}`}
            aria-current={tab === id ? 'page' : undefined}
            onClick={() => setTab(id)}
          >
            {tab === id && <motion.i layoutId="nav" className="nav-pill" />}
            <Icon size={18} />
            <span className="grow">{tr(zh, en)}</span>
            {id === 'capture' && capturing && <Tag tone="warning">{tr('进行中', 'On')}</Tag>}
          </button>
        ))}
      </nav>

      <div className="side-foot">
        <Button
          kind="quiet"
          icon={dark ? tr('换成浅色', 'Use light theme') : tr('换成深色', 'Use dark theme')}
          onClick={() =>
            void attempt(async () => setSettings(await tauriApi.updateAppSettings({ ...settings, themeMode: dark ? 'light' : 'dark' })))
          }
        >
          {dark ? <Sun size={17} /> : <Moon size={17} />}
        </Button>
        <Button kind="quiet" icon={tr('关闭或退出', 'Close or quit')} onClick={openLeaveMenu}>
          <LogOut size={17} />
        </Button>
        <span className="muted num clip" style={{ marginLeft: 'auto', fontSize: 11.5 }}>
          {status.version?.replace(/^calibox-core\s+/i, '')}
        </span>
      </div>
      <Menu menu={menu} onClose={() => setMenu(null)} />
    </aside>
  );
}
