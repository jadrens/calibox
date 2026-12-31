import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import { ChevronRight, Copy, Download, RefreshCw } from 'lucide-react';
import { animate, AnimatePresence } from 'motion/react';
import { type FormEvent, lazy, Suspense, useEffect, useRef, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { motionReduced, SLOW } from '~/app/motion';
import { useCore } from '~/app/useCore';
import { useNodes } from '~/app/useNodes';
import { NodeName } from '~/components/NodeName';
import { Delay } from '~/components/NodeGrid';
import { Button, GeodataProgressView, Loading, LoadFailed, Page, Select, Swap } from '~/components/ui';
import { TrafficChart } from '~/components/TrafficChart';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  appSettingsAtom,
  attempt,
  geodataDownloadAtom,
  memorySampleAtom,
  notify,
  platformInfoAtom,
  profilesAtom,
  refreshAll,
  trafficHistoryAtom,
  warningsAtom,
} from '~/store/app';
import type { ConnectivityTargetResult, OutboundIpInfo } from '~/types/ipc';
import {
  delayColor,
  formatBytes,
  formatHumanWarning,
  formatSpeedParts,
  isPlaintextHttpUrl,
  resolveDelay,
} from '~/utils/format';
import { parseGroupName } from '~/utils/relayNames';

let nodeSheetPromise: Promise<{ default: typeof import('~/components/NodeSheet').NodeSheet }> | null = null;

export function preloadNodeSheet() {
  nodeSheetPromise ??= import('~/components/NodeSheet').then((m) => ({ default: m.NodeSheet }));
  return nodeSheetPromise;
}

const LazyNodeSheet = lazy(preloadNodeSheet);

function ProfileSelect() {
  const { t } = useI18n();
  const profiles = useAtomValue(profilesAtom) ?? [];
  const active = profiles.find((p) => p.active);
  const [busy, setBusy] = useState(false);
  return (
    <Select
      className="title-select"
      label={t('Current profile')}
      value={active?.id ?? ''}
      disabled={busy}
      onChange={async (id) => {
        setBusy(true);
        await attempt(() => tauriApi.activateProfile(id), t('Profile switched'));
        setBusy(false);
        refreshAll();
      }}
      options={profiles.map((p) => ({ value: p.id, label: p.name }))}
    >
      <h1 className="clip">{active?.name ?? t('Choose a profile')}</h1>
    </Select>
  );
}

function FirstRun() {
  const { t } = useI18n();
  const { start } = useCore();
  const [url, setUrl] = useState('');
  const [busy, setBusy] = useState(false);
  const setTab = useSetAtom(activeTabAtom);

  const add = async (action: () => Promise<unknown>) => {
    setBusy(true);
    const profile = await attempt(action);
    refreshAll();
    if (profile) await start();
    setBusy(false);
  };
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const target = url.trim();
    void add(() =>
      tauriApi.createSubscriptionProfile({
        name: target.match(/^https?:\/\/([^/:?#]+)/)?.[1] ?? t('Subscription'),
        url: target,
        downloadProxy: { mode: 'direct' },
        updateIntervalHours: 24,
        autoUpdate: true,
        activate: true,
      }),
    );
  };

  return (
    <div className="start">
      <h1>{t('Add a profile first')}</h1>
      <p className="muted">
        {t('Paste a subscription link. Clash, Xray and sing-box formats are converted for you.')}
      </p>
      <form className="row" style={{ width: '100%' }} onSubmit={submit}>
        <input
          className="input grow"
          placeholder="https://"
          aria-label={t('Subscription link')}
          value={url}
          onChange={(e) => setUrl(e.target.value)}
        />
        <Button kind="primary" type="submit" busy={busy} disabled={!/^https?:\/\/.+/.test(url.trim())}>
          {busy ? t('Importing…') : t('Import and start')}
        </Button>
      </form>
      {isPlaintextHttpUrl(url) && (
        <small style={{ color: 'var(--warning)' }}>
          {t('This link uses HTTP instead of HTTPS. Use HTTPS when available.')}
        </small>
      )}
      <div className="row">
        <Button disabled={busy} onClick={() => void add(() => tauriApi.importLocalProfileFromDialog(true))}>
          {t('Open a file')}
        </Button>
        <Button kind="quiet" onClick={() => setTab('profiles')}>
          {t('More options')}
        </Button>
      </div>
    </div>
  );
}

export function NotRunning() {
  const { t } = useI18n();
  const { status, busy, tun, start, startWithoutTun } = useCore();
  const geodata = useAtomValue(geodataDownloadAtom);
  const setTab = useSetAtom(activeTabAtom);
  const failed = status.state === 'error';
  const starting = busy || (!failed && geodata !== null);
  return (
    <div className="start" key={failed ? 'failed' : 'ready'}>
      <h1>
        {failed
          ? t('It did not start')
          : starting
            ? t('Starting…')
            : t('The core is not running')}
      </h1>
      {failed ? (
        <div className="code">{status.error}</div>
      ) : geodata ? (
        <div className="start-download" role="status" aria-live="polite">
          <Download size={18} />
          <GeodataProgressView geodata={geodata} className="start-download-body" />
        </div>
      ) : (
        <p className="muted">
          {t('System proxy and TUN on the left take effect once it runs.')}
        </p>
      )}
      <div className="row wrap">
        <Button kind="primary" busy={starting} onClick={() => void start()}>
          {starting ? t('Please wait…') : failed ? t('Retry') : t('Start')}
        </Button>
        {failed && (
          <>
            {tun.enabled && (
              <Button disabled={busy} onClick={() => void startWithoutTun()}>
                {t('Start without TUN')}
              </Button>
            )}
            <Button kind="quiet" onClick={() => setTab('profiles')}>
              {t('Open profiles')}
            </Button>
            <Button kind="quiet" onClick={() => setTab('logs')}>
              {t('Open logs')}
            </Button>
          </>
        )}
      </div>
    </div>
  );
}

function Warnings() {
  const { t } = useI18n();
  const { tun, canAuthorize, authorize, busy } = useCore();
  const platform = useAtomValue(platformInfoAtom)?.platform;
  const list = useAtomValue(warningsAtom).map((w) => formatHumanWarning(w, platform, t));
  if (list.length === 0) return null;
  return (
    <details className="notice">
      <summary>{t('{0} feature(s) not fully active', list.length)}</summary>
      {list.map((w, i) => (
        <p key={i}>
          <b>{w.title}</b>
          <br />
          {w.description}
        </p>
      ))}
      {canAuthorize && !tun.privilegeReady && list.some((w) => w.canAuthorize) && (
        <Button small busy={busy} style={{ marginTop: 10 }} onClick={() => void authorize()}>
          {t('Authorize')}
        </Button>
      )}
    </details>
  );
}

/** Counts to the next speed. It writes the text itself, so React has nothing to do between two samples. */
function Speed({ value }: { value: number }) {
  const number = useRef<HTMLSpanElement>(null);
  const unit = useRef<HTMLSpanElement>(null);
  const now = useRef(value);
  const [first] = useState(() => formatSpeedParts(value));
  useEffect(() => {
    const show = (v: number) => {
      now.current = v;
      const parts = formatSpeedParts(v);
      if (number.current) number.current.textContent = parts.value;
      if (unit.current) unit.current.textContent = parts.unit;
    };
    if (motionReduced() || now.current === value) return show(value);
    const count = animate(now.current, value, { duration: SLOW, ease: 'easeOut', onUpdate: show });
    return () => count.stop();
  }, [value]);
  return (
    <b>
      <span ref={number} className="speed-value">
        {first.value}
      </span>
      <span ref={unit}>{first.unit}</span>
    </b>
  );
}

function Speeds() {
  const { t } = useI18n();
  const history = useAtomValue(trafficHistoryAtom);
  const memory = useAtomValue(memorySampleAtom);
  const last = history[history.length - 1];
  return (
    <div className="speeds">
      <div className="speed">
        <small>
          <i style={{ background: 'var(--download)' }} />
          {t('Download')}
        </small>
        <Speed value={last?.down ?? 0} />
      </div>
      <div className="speed">
        <small>
          <i style={{ background: 'var(--upload)' }} />
          {t('Upload')}
        </small>
        <Speed value={last?.up ?? 0} />
      </div>
      <div className="facts num">
        <div>
          <small>{t('Downloaded')}</small>
          {formatBytes(last?.downTotal ?? 0)}
        </div>
        <div>
          <small>{t('Uploaded')}</small>
          {formatBytes(last?.upTotal ?? 0)}
        </div>
        <div>
          <small>{t('Memory')}</small>
          {formatBytes(memory.inuse)}
        </div>
      </div>
    </div>
  );
}

function QuickGroups() {
  const { t } = useI18n();
  const nodes = useNodes();
  const [open, setOpen] = useState<string | null>(null);
  const proxies = nodes.proxies ?? {};
  useEffect(() => {
    if (nodes.groups.length === 0) return;
    const timer = window.setTimeout(() => void preloadNodeSheet(), 120);
    return () => window.clearTimeout(timer);
  }, [nodes.groups.length]);
  return (
    <section className="card">
      <div className="subhead">{t('Groups')}</div>
      {!nodes.proxies && (nodes.error ? <LoadFailed error={nodes.error} onRetry={nodes.load} /> : <Loading rows={5} />)}
      {nodes.proxies && nodes.groups.length === 0 && <p className="muted">{t('This profile has no groups.')}</p>}
      {nodes.groups.map((g) => {
        const delay = resolveDelay(proxies, g.name);
        const busy = nodes.testing.has(g.name);
        return (
          <button
            key={g.name}
            type="button"
            className="quick"
            onPointerEnter={() => void preloadNodeSheet()}
            onFocus={() => void preloadNodeSheet()}
            onClick={() => setOpen(g.name)}
            onContextMenu={(e) => {
              e.preventDefault();
              if (!busy) void nodes.testGroup(g.name);
            }}
          >
            <span className="clip">
              <NodeName name={parseGroupName(g.name).displayName} group />
            </span>
            <span className="muted">
              <Swap id={g.now ?? ''}>{g.now ? parseGroupName(g.now).displayName : t('Automatic')}</Swap>
            </span>
            <span className="num" style={{ color: delayColor(delay) }}>
              <Delay busy={busy} delay={delay} />
            </span>
            <ChevronRight size={16} className="muted" />
          </button>
        );
      })}
      <Suspense fallback={null}>
        <AnimatePresence>{open && <LazyNodeSheet key={open} name={open} nodes={nodes} onClose={() => setOpen(null)} />}</AnimatePresence>
      </Suspense>
    </section>
  );
}

function NetworkFacts() {
  const { t } = useI18n();
  const { status } = useCore();
  const allowLan = useAtomValue(appSettingsAtom).allowLan;
  const [lan, setLan] = useState<string[]>([]);
  const [exit, setExit] = useState<OutboundIpInfo | null>(null);
  const [sites, setSites] = useState<ConnectivityTargetResult[]>([]);
  const [busy, setBusy] = useState(false);
  useEffect(() => void tauriApi.getLanIps().then((ips) => setLan(ips ?? []), () => {}), []);

  const copy = (text: string) => {
    void navigator.clipboard?.writeText(text);
    notify(t('Copied {0}', text), 'success');
  };
  const check = async () => {
    setBusy(true);
    await Promise.all([
      attempt(async () => setExit(await tauriApi.probeOutboundIp())),
      attempt(async () => setSites(await tauriApi.probeConnectivity())),
    ]);
    setBusy(false);
  };

  return (
    <>
      <section className="card">
        <div className="subhead">
          {t('Connectivity')}
          <Button small busy={busy} onClick={() => void check()}>
            {!busy && <RefreshCw size={13} />}
            {busy ? t('Checking…') : t('Check')}
          </Button>
        </div>
        <div className="line">
          <span className="muted">{t('Exit IP')}</span>
          <span className="grow num selectable clip" style={{ textAlign: 'right' }}>
            {exit ? [exit.ip, exit.country].filter(Boolean).join(' · ') : t('Not checked')}
          </span>
        </div>
        {sites.map((s) => (
          <div key={s.name} className="line">
            <span className="muted">{s.name}</span>
            <span className="grow num" style={{ textAlign: 'right', color: s.ok ? delayColor(s.latencyMs) : 'var(--danger)' }}>
              {s.ok ? `${s.latencyMs ?? '—'} ms` : t('Unreachable')}
            </span>
          </div>
        ))}
      </section>
      <section className="card">
        <div className="subhead">
          {t('Proxy address')}
          <Button
            small
            title={t('Paste it into a terminal to use the proxy there')}
            onClick={() =>
              void attempt(async () => {
                await navigator.clipboard?.writeText(await tauriApi.getProxyEnvCommand());
              }, t('Terminal proxy command copied'))
            }
          >
            {t('Copy for terminal')}
          </Button>
        </div>
        {['127.0.0.1', ...(allowLan ? lan : [])].map((ip) => (
          <div key={ip} className="line">
            <span className="muted">{ip === '127.0.0.1' ? t('This computer') : t('LAN')}</span>
            <span className="grow num selectable" style={{ textAlign: 'right' }}>
              {ip}:{status.proxyPort}
            </span>
            <Button kind="quiet" small icon={t('Copy')} onClick={() => copy(`${ip}:${status.proxyPort}`)}>
              <Copy size={13} />
            </Button>
          </div>
        ))}
      </section>
    </>
  );
}

export function HomePage() {
  const { running } = useCore();
  const [profiles] = useAtom(profilesAtom);

  if (!running) {
    return (
      <Page title={profiles?.length ? <ProfileSelect /> : ''}>
        <div style={{ display: 'grid', minHeight: '100%' }}>{profiles?.length === 0 ? <FirstRun /> : <NotRunning />}</div>
      </Page>
    );
  }
  return (
    <Page title={<ProfileSelect />}>
      <Warnings />
      <div className="home stagger">
        <section className="card home-traffic">
          <Speeds />
          <TrafficChart />
        </section>
        <QuickGroups />
        <div className="home-side">
          <NetworkFacts />
        </div>
      </div>
    </Page>
  );
}
