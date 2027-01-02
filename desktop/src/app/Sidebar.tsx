import { useAtom, useAtomValue } from 'jotai';
import {
  Activity,
  BarChart3,
  FileText,
  Globe,
  House,
  Languages,
  Leaf,
  LogOut,
  Moon,
  Network,
  PanelBottomClose,
  Power,
  Radar,
  RotateCcw,
  Route,
  ScrollText,
  Settings,
  Sun,
  Unplug,
  Waypoints,
} from 'lucide-react';
import { motion } from 'motion/react';
import { type ReactNode, useEffect, useMemo, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Menu, type MenuState, Segmented, Spinner, Swap, Tag } from '~/components/ui';
import { ensureLanguage, LANGUAGES, msg, resolveLanguage, useI18n } from '~/i18n';
import {
  activeTabAtom,
  appSettingsAtom,
  attempt,
  captureActiveAtom,
  darkThemeAtom,
  geodataDownloadAtom,
  type AppTab,
} from '~/store/app';
import { formatDuration } from '~/utils/format';
import { useCore, useDocumentVisible } from './useCore';

export const NAV: Array<{ id: AppTab; name: string; icon: typeof Activity }> = [
  { id: 'overview', name: msg('Home'), icon: House },
  { id: 'proxies', name: msg('Nodes'), icon: Globe },
  { id: 'profiles', name: msg('Profiles'), icon: FileText },
  { id: 'connections', name: msg('Connections'), icon: Network },
  { id: 'rules', name: msg('Rules'), icon: Route },
  { id: 'logs', name: msg('Logs'), icon: ScrollText },
  { id: 'stats', name: msg('Statistics'), icon: BarChart3 },
  { id: 'capture', name: msg('Capture'), icon: Radar },
  { id: 'settings', name: msg('Settings'), icon: Settings },
];

/** Pages about traffic and about the app itself stand apart from what is used most. */
const GROUP_STARTS = new Set<AppTab>(['connections', 'settings']);
const mac = navigator.userAgent.includes('Mac');

function Uptime({ startedAt }: { startedAt: string | null }) {
  const { t } = useI18n();
  const visible = useDocumentVisible();
  const startedMs = useMemo(() => (startedAt ? Date.parse(startedAt) : Number.NaN), [startedAt]);
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!startedAt || !visible) return;
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [startedAt, visible]);
  if (!startedAt || Number.isNaN(startedMs)) return null;
  return formatDuration(Math.max(0, (now - startedMs) / 1000), t);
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

export function Sidebar({
  onPreloadTab,
  onSelectTab,
}: {
  onPreloadTab?: (tab: AppTab) => void;
  onSelectTab?: (tab: AppTab) => void;
} = {}) {
  const { t, lang } = useI18n();
  const core = useCore();
  const { status, running, busy, proxy, tun } = core;
  const [tab, setTab] = useAtom(activeTabAtom);
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const capturing = useAtomValue(captureActiveAtom);
  const geodata = useAtomValue(geodataDownloadAtom);
  const [menu, setMenu] = useState<MenuState | null>(null);

  const geodataHint = geodata
    ? geodata.total > 0
      ? `${geodata.name} · ${Math.min(100, Math.round((geodata.received / geodata.total) * 100))}%`
      : geodata.name
    : null;

  const stateText = {
    running: t('Running'),
    starting: t('Starting'),
    stopping: t('Stopping'),
    error: t('Failed'),
    stopped: t('Stopped'),
  }[status.state];
  const dot = status.state === 'starting' || status.state === 'stopping' ? 'busy' : status.state;
  const dark = useAtomValue(darkThemeAtom);
  const action = running ? t('Stop') : status.state === 'error' ? t('Click to retry') : t('Click to start');

  const save = (change: Partial<typeof settings>) =>
    void attempt(async () => {
      if (change.language !== undefined) {
        await ensureLanguage(resolveLanguage(change.language));
      }
      setSettings(await tauriApi.updateAppSettings({ ...settings, ...change }));
    });
  const openLanguageMenu = (e: React.MouseEvent) =>
    setMenu({
      x: e.clientX,
      y: e.clientY,
      items: [{ id: 'system', name: t('Follow system') }, ...LANGUAGES].map(({ id, name }) => ({
        label: name,
        checked: id === (settings.language === 'system' ? 'system' : lang),
        run: () => save({ language: id }),
      })),
    });

  const openLeaveMenu = (e: React.MouseEvent) =>
    setMenu({
      x: e.clientX,
      y: e.clientY,
      items: [
        { label: t('Hide to tray'), icon: PanelBottomClose, run: tauriApi.hideToTray },
        { label: t('Light mode: close the window, free memory'), icon: Leaf, run: tauriApi.enterLightweightMode },
        ...(running
          ? [{ label: t('Detached mode: quit, keep the core running'), icon: Unplug, run: () => tauriApi.quitApp(true) }]
          : []),
        { label: running ? t('Quit and stop the core') : t('Quit'), icon: Power, danger: true, run: () => tauriApi.quitApp(false) },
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
          <Swap id={busy ? 'busy' : 'power'}>{busy ? <Spinner /> : <Power size={22} strokeWidth={2.4} />}</Swap>
        </button>
        <div className="grow">
          <b className="clip" role="status">
            <Swap id={stateText}>{stateText}</Swap>
          </b>
          <small className="num clip">
            {running ? <Uptime startedAt={status.startedAt} /> : geodataHint ?? (!busy && action)}
          </small>
        </div>
        {running && (
          <Button kind="quiet" icon={t('Restart the core')} disabled={busy} onClick={() => void core.restart()}>
            <RotateCcw size={16} />
          </Button>
        )}
      </div>

      <div className="tiles">
        <Tile
          on={proxy.enabled}
          icon={<Globe size={18} />}
          label={t('Proxy')}
          hint={proxy.enabled ? (running ? t('On') : t('On after start')) : t('Off')}
          disabled={busy}
          onChange={(v) => void core.setProxy(v)}
        />
        <Tile
          on={tun.enabled}
          icon={<Waypoints size={18} />}
          label="TUN"
          hint={
            !tun.supported
              ? t('Unavailable')
              : tun.enabled && !tun.privilegeReady
                ? t('Not authorized')
                : tun.enabled
                  ? running
                    ? t('On')
                    : t('On after start')
                  : t('Off')
          }
          disabled={busy || !tun.supported}
          onChange={(v) => void core.setTun(v)}
        />
      </div>
      <Segmented
        value={core.mode}
        label={t('Routing mode')}
        onChange={(m) => void core.setMode(m)}
        options={[
          { value: 'rule', label: t('Rule') },
          { value: 'global', label: t('Global') },
          { value: 'direct', label: t('Direct') },
        ]}
      />

      <nav className="nav" aria-label={t('Pages')}>
        {NAV.map(({ id, name, icon: Icon }, i) => (
          <button
            key={id}
            type="button"
            className={`app-nav-item ${tab === id ? 'active' : ''} ${GROUP_STARTS.has(id) ? 'group-start' : ''}`}
            title={`${t(name)} (${mac ? '⌘' : 'Ctrl+'}${i + 1})`}
            aria-current={tab === id ? 'page' : undefined}
            onPointerEnter={() => onPreloadTab?.(id)}
            onFocus={() => onPreloadTab?.(id)}
            onClick={() => (onSelectTab ?? setTab)(id)}
          >
            {tab === id && <motion.i layoutId="nav" className="nav-pill" />}
            <Icon size={18} />
            <span className="grow">{t(name)}</span>
            {id === 'capture' && capturing && <Tag tone="warning">{t('Active')}</Tag>}
          </button>
        ))}
      </nav>

      <div className="side-foot">
        <Button
          kind="quiet"
          icon={dark ? t('Use light theme') : t('Use dark theme')}
          onClick={() => save({ themeMode: dark ? 'light' : 'dark' })}
        >
          {dark ? <Sun size={17} /> : <Moon size={17} />}
        </Button>
        <Button kind="quiet" icon={t('Language')} onClick={openLanguageMenu}>
          <Languages size={17} />
        </Button>
        <Button kind="quiet" icon={t('Close or quit')} onClick={openLeaveMenu}>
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
