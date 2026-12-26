import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import { ChevronDown, Copy, RefreshCw } from 'lucide-react';
import { type FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, Page, Segmented } from '~/components/ui';
import { TrafficChart } from '~/components/TrafficChart';
import { useI18n } from '~/i18n';
import {
  activeGroupAtom,
  activeTabAtom,
  apiConfigAtom,
  attempt,
  memorySampleAtom,
  notify,
  outboundModeAtom,
  platformInfoAtom,
  profilesAtom,
  refreshAll,
  trafficHistoryAtom,
  warningsAtom,
} from '~/store/app';
import type { ProxyItem } from '~/types/calibox';
import type { ConnectivityTargetResult, OutboundIpInfo } from '~/types/ipc';
import {
  delayColor,
  formatBytes,
  formatDelayText,
  formatHumanWarning,
  formatSpeedParts,
  orderProxyGroups,
  resolveDelay,
} from '~/utils/format';
import { parseGroupName } from '~/utils/relayNames';
import { importFile } from './Profiles';

function ProfileSelect() {
  const { tr } = useI18n();
  const profiles = useAtomValue(profilesAtom) ?? [];
  const active = profiles.find((p) => p.active);
  const [busy, setBusy] = useState(false);
  return (
    <div className="title-select">
      <h1 className="clip">{active?.name ?? tr('选择配置', 'Choose a profile')}</h1>
      <ChevronDown size={16} className="muted" style={{ flex: 'none' }} />
      <select
        aria-label={tr('当前配置', 'Current profile')}
        value={active?.id ?? ''}
        disabled={busy}
        onChange={async (e) => {
          setBusy(true);
          await attempt(() => tauriApi.activateProfile(e.target.value), tr('已切换配置', 'Profile switched'));
          setBusy(false);
          refreshAll();
        }}
      >
        {!active && <option value="">{tr('选择配置', 'Choose a profile')}</option>}
        {profiles.map((p) => (
          <option key={p.id} value={p.id}>
            {p.name}
          </option>
        ))}
      </select>
    </div>
  );
}

function FirstRun() {
  const { tr } = useI18n();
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
        name: target.match(/^https?:\/\/([^/:?#]+)/)?.[1] ?? tr('订阅', 'Subscription'),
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
      <h1>{tr('先添加一个配置', 'Add a profile first')}</h1>
      <p className="muted">
        {tr(
          '粘贴订阅链接即可。Clash、Xray、sing-box 的格式会自动转换。',
          'Paste a subscription link. Clash, Xray and sing-box formats are converted for you.',
        )}
      </p>
      <form className="row" style={{ width: '100%' }} onSubmit={submit}>
        <input
          className="input grow"
          style={{ height: 38 }}
          placeholder="https://"
          aria-label={tr('订阅链接', 'Subscription link')}
          value={url}
          onChange={(e) => setUrl(e.target.value)}
        />
        <Button kind="primary" type="submit" disabled={busy || !/^https?:\/\/.+/.test(url.trim())}>
          {busy ? tr('正在导入…', 'Importing…') : tr('导入并启动', 'Import and start')}
        </Button>
      </form>
      <div className="row">
        <Button disabled={busy} onClick={() => void add(() => importFile(true))}>
          {tr('打开本地文件', 'Open a file')}
        </Button>
        <Button kind="quiet" onClick={() => setTab('profiles')}>
          {tr('更多选项', 'More options')}
        </Button>
      </div>
    </div>
  );
}

function NotRunning() {
  const { tr } = useI18n();
  const { status, busy, tun, start, startWithoutTun } = useCore();
  const setTab = useSetAtom(activeTabAtom);
  const failed = status.state === 'error';
  return (
    <div className="start">
      <h1>
        {failed
          ? tr('没能启动', 'It did not start')
          : busy
            ? tr('正在启动…', 'Starting…')
            : tr('内核没有运行', 'The core is not running')}
      </h1>
      {failed ? (
        <div className="code">{status.error}</div>
      ) : (
        <p className="muted">
          {tr('启动后，左边打开的系统代理和 TUN 才会接管网络。', 'System proxy and TUN on the left take effect once it runs.')}
        </p>
      )}
      <div className="row wrap">
        <Button kind="primary" disabled={busy} onClick={() => void start()}>
          {busy ? tr('请稍候…', 'Please wait…') : failed ? tr('重试', 'Retry') : tr('启动', 'Start')}
        </Button>
        {failed && (
          <>
            {tun.enabled && (
              <Button disabled={busy} onClick={() => void startWithoutTun()}>
                {tr('关闭 TUN 再启动', 'Start without TUN')}
              </Button>
            )}
            <Button kind="quiet" onClick={() => setTab('profiles')}>
              {tr('查看配置', 'Open profiles')}
            </Button>
            <Button kind="quiet" onClick={() => setTab('logs')}>
              {tr('查看日志', 'Open logs')}
            </Button>
          </>
        )}
      </div>
    </div>
  );
}

function Warnings() {
  const { tr, isZh } = useI18n();
  const { tun, canAuthorize, authorize, busy } = useCore();
  const platform = useAtomValue(platformInfoAtom)?.platform;
  const list = useAtomValue(warningsAtom).map((w) => formatHumanWarning(w, platform, isZh));
  if (list.length === 0) return null;
  return (
    <details className="notice">
      <summary>{tr(`有 ${list.length} 项功能没有完全生效`, `${list.length} feature(s) not fully active`)}</summary>
      {list.map((w, i) => (
        <p key={i}>
          <b>{w.title}</b>
          <br />
          {w.description}
        </p>
      ))}
      {canAuthorize && !tun.privilegeReady && list.some((w) => w.canAuthorize) && (
        <Button small disabled={busy} style={{ marginTop: 10 }} onClick={() => void authorize()}>
          {tr('授权', 'Authorize')}
        </Button>
      )}
    </details>
  );
}

function Speeds() {
  const { tr } = useI18n();
  const history = useAtomValue(trafficHistoryAtom);
  const memory = useAtomValue(memorySampleAtom);
  const last = history[history.length - 1];
  const down = formatSpeedParts(last?.down ?? 0);
  const up = formatSpeedParts(last?.up ?? 0);
  return (
    <div className="speeds">
      <div className="speed">
        <small>
          <i style={{ background: 'var(--download)' }} />
          {tr('下载', 'Download')}
        </small>
        <b>
          {down.value}
          <span>{down.unit}</span>
        </b>
      </div>
      <div className="speed">
        <small>
          <i style={{ background: 'var(--upload)' }} />
          {tr('上传', 'Upload')}
        </small>
        <b>
          {up.value}
          <span>{up.unit}</span>
        </b>
      </div>
      <div className="facts num">
        <div>
          <small>{tr('累计下载', 'Downloaded')}</small>
          {formatBytes(last?.downTotal ?? 0)}
        </div>
        <div>
          <small>{tr('累计上传', 'Uploaded')}</small>
          {formatBytes(last?.upTotal ?? 0)}
        </div>
        <div>
          <small>{tr('内存', 'Memory')}</small>
          {formatBytes(memory.inuse)}
        </div>
      </div>
    </div>
  );
}

function QuickGroups({ title = true }: { title?: boolean }) {
  const { tr, isZh } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const mode = useAtomValue(outboundModeAtom);
  const setTab = useSetAtom(activeTabAtom);
  const setGroup = useSetAtom(activeGroupAtom);
  const [proxies, setProxies] = useState<Record<string, ProxyItem>>({});
  const load = useCallback(async () => {
    const res = await attempt(() => caliboxApi.getProxies(api));
    if (res) setProxies(res.proxies ?? {});
  }, [api]);
  useEffect(() => void load(), [load]);
  useRefresh(load);
  const groups = useMemo(() => orderProxyGroups(proxies, mode), [proxies, mode]);

  return (
    <section>
      {title && <div className="subhead">{tr('策略组', 'Groups')}</div>}
      {groups.length === 0 && <p className="muted">{tr('这个配置没有策略组。', 'This profile has no groups.')}</p>}
      {groups.map((g) => {
        const delay = resolveDelay(proxies, g.name);
        const selectable = !['LoadBalance', 'Relay'].includes(g.type);
        return (
          <div key={g.name} className="quick">
            <button
              type="button"
              className="link clip"
              title={g.name}
              onClick={() => {
                setGroup(g.name);
                setTab('proxies');
              }}
            >
              {parseGroupName(g.name).displayName}
            </button>
            {selectable ? (
              <select
                className="select bare"
                aria-label={tr(`${g.name} 使用的节点`, `Node for ${g.name}`)}
                value={g.now ?? ''}
                onChange={async (e) => {
                  await attempt(() => caliboxApi.selectProxy(api, g.name, e.target.value));
                  await load();
                  void tauriApi.syncTrayProxies().catch(() => {});
                }}
              >
                {(g.all ?? []).map((n) => (
                  <option key={n} value={n}>
                    {n}
                  </option>
                ))}
              </select>
            ) : (
              <span className="muted clip">{g.now}</span>
            )}
            <span className="num" style={{ color: delayColor(delay), textAlign: 'right' }}>
              {formatDelayText(delay, isZh)}
            </span>
          </div>
        );
      })}
    </section>
  );
}

function NetworkFacts() {
  const { tr } = useI18n();
  const { status } = useCore();
  const [lan, setLan] = useState<string[]>([]);
  const [exit, setExit] = useState<OutboundIpInfo | null>(null);
  const [sites, setSites] = useState<ConnectivityTargetResult[]>([]);
  const [busy, setBusy] = useState(false);
  useEffect(() => void tauriApi.getLanIps().then((ips) => setLan(ips ?? []), () => {}), []);

  const copy = (text: string) => {
    void navigator.clipboard?.writeText(text);
    notify(tr(`已复制 ${text}`, `Copied ${text}`), 'success');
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
    <div className="stack" style={{ gap: 22 }}>
      <section>
        <div className="subhead">
          {tr('连通检测', 'Connectivity')}
          <Button small disabled={busy} onClick={() => void check()}>
            <RefreshCw size={13} />
            {busy ? tr('检测中…', 'Checking…') : tr('检测', 'Check')}
          </Button>
        </div>
        <div className="line">
          <span className="muted">{tr('出口 IP', 'Exit IP')}</span>
          <span className="grow num selectable clip" style={{ textAlign: 'right' }}>
            {exit ? [exit.ip, exit.country].filter(Boolean).join(' · ') : tr('未检测', 'Not checked')}
          </span>
        </div>
        {sites.map((s) => (
          <div key={s.name} className="line">
            <span className="muted">{s.name}</span>
            <span className="grow num" style={{ textAlign: 'right', color: s.ok ? delayColor(s.latencyMs) : 'var(--danger)' }}>
              {s.ok ? `${s.latencyMs ?? '—'} ms` : tr('连不上', 'Failed')}
            </span>
          </div>
        ))}
      </section>
      <section>
        <div className="subhead">
          {tr('代理地址', 'Proxy address')}
          <Button
            small
            title={tr('复制后粘贴到终端，让终端走代理', 'Paste it into a terminal to use the proxy there')}
            onClick={() =>
              void attempt(async () => {
                await navigator.clipboard?.writeText(await tauriApi.getProxyEnvCommand());
              }, tr('已复制终端代理命令', 'Terminal proxy command copied'))
            }
          >
            {tr('复制终端命令', 'Copy for terminal')}
          </Button>
        </div>
        {['127.0.0.1', ...lan].map((ip) => (
          <div key={ip} className="line">
            <span className="muted">{ip === '127.0.0.1' ? tr('本机', 'This computer') : tr('局域网', 'LAN')}</span>
            <span className="grow num selectable" style={{ textAlign: 'right' }}>
              {ip}:{status.proxyPort}
            </span>
            <Button kind="quiet" small icon={tr('复制', 'Copy')} onClick={() => copy(`${ip}:${status.proxyPort}`)}>
              <Copy size={13} />
            </Button>
          </div>
        ))}
      </section>
    </div>
  );
}

export function HomePage() {
  const { tr } = useI18n();
  const { running } = useCore();
  const [profiles] = useAtom(profilesAtom);
  const [view, setView] = useState<'groups' | 'network'>('groups');
  const narrow = useNarrow();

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
      <Speeds />
      <TrafficChart />
      {narrow ? (
        <div className="stack">
          <Segmented
            value={view}
            label={tr('显示内容', 'View')}
            onChange={setView}
            options={[
              { value: 'groups', label: tr('策略组', 'Groups') },
              { value: 'network', label: tr('网络', 'Network') },
            ]}
          />
          {view === 'groups' ? <QuickGroups title={false} /> : <NetworkFacts />}
        </div>
      ) : (
        <div className="home-columns">
          <QuickGroups />
          <NetworkFacts />
        </div>
      )}
    </Page>
  );
}

function useNarrow() {
  const query = '(max-width: 980px)';
  const [narrow, setNarrow] = useState(() => window.matchMedia(query).matches);
  useEffect(() => {
    const media = window.matchMedia(query);
    const sync = () => setNarrow(media.matches);
    media.addEventListener('change', sync);
    return () => media.removeEventListener('change', sync);
  }, []);
  return narrow;
}
