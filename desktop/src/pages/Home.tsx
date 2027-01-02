import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  ArrowDown,
  ArrowRight,
  ArrowUp,
  Copy,
  Download,
  FileText,
  Gauge,
  Globe,
  MemoryStick,
  Network,
  Plug,
  RefreshCw,
  Route,
  Terminal,
  Wifi,
  Zap,
} from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { type FormEvent, lazy, Suspense, useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useDocumentVisible, useRefresh } from '~/app/useCore';
import { type Nodes, useNodes } from '~/app/useNodes';
import { NodeName } from '~/components/NodeName';
import { Delay } from '~/components/Delay';
import { Button, GeodataProgressView, Loading, LoadFailed, Page, Segmented, Select, Swap } from '~/components/ui';
import { Speed } from '~/components/Speed';
import { TestAddress } from '~/components/TestAddress';
import { TrafficChart } from '~/components/TrafficChart';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  apiConfigAtom,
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
  formatExpireDate,
  formatHumanWarning,
  formatRelativeUpdate,
  isPlaintextHttpUrl,
  quotaBarColor,
  resolveDelay,
} from '~/utils/format';
import { parseGroupName, splitRelayName } from '~/utils/relayNames';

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

function ModeSelect() {
  const { t } = useI18n();
  const core = useCore();
  return (
    <Segmented
      value={core.mode}
      label={t('Routing mode')}
      onChange={(m) => void core.setMode(m)}
      options={[
        { value: 'rule', label: t('Rule'), icon: Route },
        { value: 'global', label: t('Global'), icon: Globe },
        { value: 'direct', label: t('Direct'), icon: ArrowRight },
      ]}
    />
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
          <ArrowDown size={15} style={{ color: 'var(--download)' }} aria-hidden="true" />
          {t('Download')}
        </small>
        <Speed value={last?.down ?? 0} />
        <small className="num">
          {t('Downloaded')} {formatBytes(last?.downTotal ?? 0)}
        </small>
      </div>
      <div className="speed">
        <small>
          <ArrowUp size={15} style={{ color: 'var(--upload)' }} aria-hidden="true" />
          {t('Upload')}
        </small>
        <Speed value={last?.up ?? 0} />
        <small className="num">
          {t('Uploaded')} {formatBytes(last?.upTotal ?? 0)}
        </small>
      </div>
      <small className="muted with-icon num speeds-memory">
        <MemoryStick size={14} aria-hidden="true" />
        {t('Memory')} {formatBytes(memory.inuse)}
      </small>
    </div>
  );
}

/** What a group uses now. The relay is a label of its own, as on the page of nodes. */
function Choice({ name }: { name: string }) {
  const { base, tag } = splitRelayName(name);
  return (
    <>
      <span className="clip">{parseGroupName(base).displayName}</span>
      {tag && <span className="node-badge node-pick">{tag}</span>}
    </>
  );
}

function TestAll({ nodes }: { nodes: Nodes }) {
  const { t } = useI18n();
  if (nodes.groups.length === 0) return null;
  return (
    <Button icon={t('Test all groups')} busy={nodes.progress !== null} onClick={() => void nodes.testAll(nodes.groups.map((g) => g.name))}>
      <Zap size={15} />
    </Button>
  );
}

function QuickGroups({ nodes }: { nodes: Nodes }) {
  const { t } = useI18n();
  const [open, setOpen] = useState<string | null>(null);
  const proxies = nodes.proxies ?? {};
  useEffect(() => {
    if (nodes.groups.length === 0) return;
    const timer = window.setTimeout(() => void preloadNodeSheet(), 120);
    return () => window.clearTimeout(timer);
  }, [nodes.groups.length]);
  return (
    <section className="home-groups" aria-label={t('Groups')}>
      {!nodes.proxies && (nodes.error ? <LoadFailed error={nodes.error} onRetry={nodes.load} /> : <Loading rows={5} />)}
      {nodes.proxies && nodes.groups.length === 0 && <p className="muted">{t('This profile has no groups.')}</p>}
      <div className="quick-grid">
        {nodes.groups.map((g) => {
          const delay = resolveDelay(proxies, g.name);
          const busy = nodes.testing.has(g.name);
          return (
            <button
              key={g.name}
              type="button"
              className="quick"
              title={g.now ? `${g.name} → ${g.now}` : g.name}
              onPointerEnter={() => void preloadNodeSheet()}
              onFocus={() => void preloadNodeSheet()}
              onClick={() => setOpen(g.name)}
              onContextMenu={(e) => {
                e.preventDefault();
                if (!busy) void nodes.testGroup(g.name);
              }}
            >
              <span className="quick-line">
                <b className="clip grow">
                  <NodeName name={parseGroupName(g.name).displayName} group />
                </b>
                <span className="num quick-delay" style={{ color: delayColor(delay) }}>
                  <Delay busy={busy} delay={delay} />
                </span>
              </span>
              <span className="quick-line muted">
                <Swap id={g.now ?? ''}>{g.now ? <Choice name={g.now} /> : t('Automatic')}</Swap>
              </span>
            </button>
          );
        })}
      </div>
      <Suspense fallback={null}>
        <AnimatePresence>{open && <LazyNodeSheet key={open} name={open} nodes={nodes} onClose={() => setOpen(null)} />}</AnimatePresence>
      </Suspense>
    </section>
  );
}

/** The numbers of the core, and what the subscription has left. */
function Overview() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const visible = useDocumentVisible();
  const profile = useAtomValue(profilesAtom)?.find((p) => p.active);
  const [connections, setConnections] = useState<number | null>(null);
  const [rules, setRules] = useState<number | null>(null);
  useEffect(() => {
    if (!visible) return;
    const read = () => void caliboxApi.getStats(api).then((s) => setConnections(s.activeConnections), () => {});
    read();
    const timer = setInterval(read, 3000);
    return () => clearInterval(timer);
  }, [api, visible]);
  const loadRules = useCallback(async () => {
    await caliboxApi.getRules(api).then((r) => setRules(r.rules.length), () => {});
  }, [api]);
  useEffect(() => void loadRules(), [loadRules]);
  useRefresh(loadRules);
  const sub = profile?.subscriptionInfo;
  const used = sub ? sub.upload + sub.download : 0;
  const percent = sub?.total ? Math.min(100, (used / sub.total) * 100) : 0;
  const facts = [
    [Network, t('Connections'), connections ?? '—'],
    [Route, t('Rules'), rules ?? '—'],
    ...(profile ? [[FileText, t('Profiles'), formatRelativeUpdate(profile.updatedAt, t)] as const] : []),
  ] as const;
  return (
    <section className="home-facts num">
      {facts.map(([Icon, label, value]) => (
        <div key={label}>
          <small className="with-icon">
            <Icon size={14} aria-hidden="true" />
            {label}
          </small>
          <b className="clip">{value}</b>
        </div>
      ))}
      {sub && sub.total > 0 && (
        <div title={formatExpireDate(sub.expire, t)}>
          <small className="with-icon">
            <Gauge size={14} aria-hidden="true" />
            {t('Subscription')}
            <span className="clip">{formatExpireDate(sub.expire, t)}</span>
          </small>
          <b className="clip">
            {formatBytes(used)} / {formatBytes(sub.total)}
          </b>
          <div className="bar">
            <i style={{ width: `${percent}%`, background: quotaBarColor(percent) }} />
          </div>
        </div>
      )}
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
          <span className="with-icon">
            <Wifi size={16} aria-hidden="true" />
            {t('Connectivity')}
          </span>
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
        {exit?.org && (
          <div className="line">
            <span className="muted">{t('Provider')}</span>
            <span className="grow clip" style={{ textAlign: 'right' }} title={exit.org}>
              {exit.org}
            </span>
          </div>
        )}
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
          <span className="with-icon">
            <Plug size={16} aria-hidden="true" />
            {t('Proxy address')}
          </span>
          <Button
            small
            title={t('Paste it into a terminal to use the proxy there')}
            onClick={() =>
              void attempt(async () => {
                await navigator.clipboard?.writeText(await tauriApi.getProxyEnvCommand());
              }, t('Terminal proxy command copied'))
            }
          >
            <Terminal size={13} />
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
      <Page title={profiles?.length ? <ProfileSelect /> : ''} tools={profiles?.length ? <ModeSelect /> : undefined}>
        <div style={{ display: 'grid', minHeight: '100%' }}>{profiles?.length === 0 ? <FirstRun /> : <NotRunning />}</div>
      </Page>
    );
  }
  return <RunningHome />;
}

function RunningHome() {
  const nodes = useNodes();
  return (
    <Page
      title={<ProfileSelect />}
      tools={
        <>
          <TestAddress />
          <TestAll nodes={nodes} />
          <ModeSelect />
        </>
      }
    >
      <Warnings />
      <div className="home stagger">
        <section className="card home-traffic">
          <Speeds />
          <TrafficChart />
        </section>
        <Overview />
        <QuickGroups nodes={nodes} />
        <div className="home-network">
          <NetworkFacts />
        </div>
      </div>
    </Page>
  );
}
