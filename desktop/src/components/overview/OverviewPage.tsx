import { openUrl } from '@tauri-apps/plugin-opener';
import { useSetAtom } from 'jotai';
import {
  Activity,
  ArrowDown,
  ArrowUp,
  ChevronRight,
  Copy,
  Cpu,
  ExternalLink,
  Eye,
  EyeOff,
  FileCode2,
  Globe,
  Layers,
  Network,
  Play,
  Power,
  RefreshCw,
  RotateCw,
  Route,
  Shield,
  Square,
  Wifi,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Badge, BrandIcon, Button, SegmentedControl, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import { useOverviewData } from '~/modules/overview/hooks';
import {
  formatBytes,
  formatUptime,
  maskIpAddress,
  splitRateParts,
} from '~/modules/overview/utils';
import {
  DEFAULT_WEB_PANEL_URL,
  WEB_PANEL_URL_KEY,
  buildWebPanelUrl,
} from '~/modules/settings/presets';
import { activeTabAtom, notify, useMihomoClient } from '~/store/app';
import type { ConnectivityTargetResult, ControllerSource, OutboundIpInfo } from '~/types/ipc';
import { SparklineChart } from './TrafficChart';

const MASK_EXIT_IP_KEY = 'calibox.maskExitIp';

export function OverviewPage() {
  const { t, lang } = useI18n();
  const setActiveTab = useSetAtom(activeTabAtom);
  const client = useMihomoClient();
  const {
    coreStatus,
    controller,
    systemProxy,
    tunStatus,
    samples,
    memorySamples,
    totalDown,
    totalUp,
    connectionsCount,
    memoryInUse,
    coreConfig,
    coreVersion,
    controllerError,
    busyAction,
    profiles,
    activeProfile,
    primaryOutbound,
    topGroups,
    refreshCoreAndSystem,
    refreshController,
    startCore,
    stopCore,
    restartCore,
    toggleSystemProxy,
    toggleTun,
    setupTunPrivilege,
    setOutboundMode,
    activateProfileQuick,
    refreshActiveSubscription,
  } = useOverviewData();

  const [exitIp, setExitIp] = useState<OutboundIpInfo | null>(null);
  const [probingIp, setProbingIp] = useState(false);
  const [maskExitIp, setMaskExitIp] = useState<boolean>(() => {
    try {
      return localStorage.getItem(MASK_EXIT_IP_KEY) === '1';
    } catch {
      return false;
    }
  });
  const [connectivityResults, setConnectivityResults] = useState<ConnectivityTargetResult[]>([]);
  const [probingConnectivity, setProbingConnectivity] = useState(false);
  const [lanIps, setLanIps] = useState<string[]>([]);
  const [busyLan, setBusyLan] = useState(false);
  const [nowMs, setNowMs] = useState<number>(() => Date.now());
  const autoProbedKeyRef = useRef<string | null>(null);

  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);
  const latest = samples[samples.length - 1];
  const isRunning = coreStatus.state === 'running';
  const isBusyCore =
    busyAction === 'core' || coreStatus.state === 'starting' || coreStatus.state === 'stopping';
  const proxyPort = coreConfig?.['mixed-port'] || coreConfig?.port || systemProxy.port || 7890;
  const uptimeLabel = isRunning ? formatUptime(coreStatus.startedAt, nowMs) : null;

  const downValues = useMemo(() => samples.map((s) => s.down), [samples]);
  const upValues = useMemo(() => samples.map((s) => s.up), [samples]);
  const downRate = splitRateParts(latest ? latest.down : 0);
  const upRate = splitRateParts(latest ? latest.up : 0);

  const refresh = useCallback(() => {
    void refreshCoreAndSystem();
    if (coreStatus.state === 'running') {
      void refreshController();
    }
    void tauriApi
      .getLanIps()
      .then((ips) => setLanIps(ips))
      .catch(() => {});
  }, [coreStatus.state, refreshCoreAndSystem, refreshController]);

  useEffect(() => {
    let cancelled = false;
    void tauriApi
      .getLanIps()
      .then((ips) => {
        if (!cancelled) setLanIps(ips);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    if (!isRunning) {
      autoProbedKeyRef.current = null;
      return;
    }
    const sessionKey = `${coreStatus.pid ?? ''}:${coreStatus.startedAt ?? 'running'}`;
    if (autoProbedKeyRef.current === sessionKey) return;
    autoProbedKeyRef.current = sessionKey;

    let cancelled = false;
    setProbingIp(true);
    void tauriApi
      .probeOutboundIp()
      .then((info) => {
        if (!cancelled) setExitIp(info);
      })
      .catch(() => {})
      .finally(() => {
        if (!cancelled) setProbingIp(false);
      });

    return () => {
      cancelled = true;
      setExitIp(null);
      setConnectivityResults([]);
    };
  }, [isRunning, coreStatus.pid, coreStatus.startedAt]);

  useEffect(() => {
    if (!isRunning || !coreStatus.startedAt) return;
    const immediate = window.setTimeout(() => {
      setNowMs(Date.now());
    }, 0);
    const timer = window.setInterval(() => {
      setNowMs(Date.now());
    }, 1000);
    return () => {
      window.clearTimeout(immediate);
      window.clearInterval(timer);
    };
  }, [isRunning, coreStatus.startedAt]);

  useEffect(() => {
    const onRefresh = () => {
      refresh();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => window.removeEventListener('calibox:refresh', onRefresh);
  }, [refresh]);

  const statusColor =
    coreStatus.state === 'running'
      ? 'var(--success)'
      : coreStatus.state === 'error'
        ? 'var(--danger)'
        : 'var(--text-muted)';

  const statusLabel =
    coreStatus.state === 'running'
      ? t('status.running')
      : coreStatus.state === 'starting'
        ? t('status.starting')
        : coreStatus.state === 'stopping'
          ? t('status.stopping')
          : coreStatus.state === 'error'
            ? t('status.error')
            : t('status.stopped');

  const modeList = coreConfig?.['mode-list']?.length
    ? coreConfig['mode-list']
    : ['rule', 'global', 'direct'];
  const currentMode = (coreConfig?.mode ?? 'rule').toLowerCase();

  const handleOpenWebPanel = () => {
    const baseUrl = localStorage.getItem(WEB_PANEL_URL_KEY) ?? DEFAULT_WEB_PANEL_URL;
    void openUrl(buildWebPanelUrl(baseUrl, controller));
  };

  const handleCopyProxyEnv = async () => {
    const cmd = `export http_proxy=http://127.0.0.1:${proxyPort} https_proxy=http://127.0.0.1:${proxyPort} all_proxy=socks5://127.0.0.1:${proxyPort}`;
    try {
      await navigator.clipboard.writeText(cmd);
      notify(t('overview.envCopied', 'Proxy environment command copied'), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleProbeExitIp = async () => {
    setProbingIp(true);
    try {
      const info = await tauriApi.probeOutboundIp();
      setExitIp(info);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setProbingIp(false);
    }
  };

  const handleToggleMaskIp = () => {
    setMaskExitIp((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(MASK_EXIT_IP_KEY, next ? '1' : '0');
      } catch {
        // Ignore storage errors
      }
      return next;
    });
  };

  const handleProbeConnectivity = async () => {
    setProbingConnectivity(true);
    try {
      const results = await tauriApi.probeConnectivity();
      setConnectivityResults(results);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setProbingConnectivity(false);
    }
  };

  const formatControllerSource = (source: ControllerSource): string => {
    if (source === 'managed') return t('overview.controllerSourceManaged', tr('Managed', '托管'));
    if (source === 'profile') return t('overview.controllerSourceProfile', tr('Profile', '配置'));
    if (source === 'manual') return t('overview.controllerSourceManual', tr('Manual', '手动'));
    return source;
  };

  const handleCopyLanUrl = async (ip: string) => {
    const url = `http://${ip}:${proxyPort}`;
    try {
      await navigator.clipboard.writeText(url);
      notify(tr(`Copied ${url}`, `已复制 ${url}`), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleToggleAllowLan = async (next: boolean) => {
    if (!isRunning) return;
    setBusyLan(true);
    try {
      await client.patchConfigs({ 'allow-lan': next });
      await refreshController();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyLan(false);
    }
  };

  const subInfo = activeProfile?.subscriptionInfo;
  const subUsed = (subInfo?.upload ?? 0) + (subInfo?.download ?? 0);
  const subTotal = subInfo?.total ?? 0;
  const subPct = subTotal > 0 ? Math.min(100, (subUsed / subTotal) * 100) : 0;

  return (
    <div className="app-page-inner">
      <div className="bento-grid">
        {/* Row 1, Span 2: Hero Current Outbound & Core Power Card */}
        <section className="bento-hero-card bento-span-2">
          <div className="bento-hero-top">
            <div className="bento-hero-meta">
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <span
                  className={`pulse-dot ${isRunning ? 'running' : ''}`}
                  style={{ background: statusColor, color: statusColor }}
                />
                <Badge tone={isRunning ? 'success' : coreStatus.state === 'error' ? 'danger' : 'neutral'}>
                  {statusLabel}
                </Badge>
                {uptimeLabel && (
                  <Badge tone="neutral">
                    <span className="tabular">{uptimeLabel}</span>
                  </Badge>
                )}
              </div>
              <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                {coreStatus.pid
                  ? `PID ${coreStatus.pid} · ${coreVersion ?? coreStatus.version ?? 'mihomo'}`
                  : (coreStatus.error ?? t('overview.service'))}
              </div>
            </div>

            <div className="bento-hero-actions">
              <Button
                size="icon"
                variant="outline"
                title={t('overview.refresh')}
                aria-label={t('overview.refresh')}
                onClick={refresh}
              >
                <RefreshCw size={15} />
              </Button>
              {isRunning && (
                <Button
                  size="icon"
                  variant="outline"
                  disabled={isBusyCore}
                  title={t('overview.restart')}
                  aria-label={t('overview.restart')}
                  onClick={() => void restartCore()}
                >
                  <RotateCw size={15} />
                </Button>
              )}
              <button
                type="button"
                className={`bento-power-btn ${isRunning ? 'running' : ''}`}
                disabled={isBusyCore}
                onClick={() => void (isRunning ? stopCore() : startCore())}
              >
                {isRunning ? <Square size={15} /> : <Play size={15} />}
                <span>{isRunning ? t('overview.stop') : t('overview.start')}</span>
              </button>
            </div>
          </div>

          <button
            type="button"
            className="bento-outbound-pill"
            onClick={() => setActiveTab('proxies')}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
              <div className="m-card-icon" style={{ width: 32, height: 32 }}>
                {primaryOutbound ? (
                  <BrandIcon name={primaryOutbound.leaf} size={17} />
                ) : (
                  <Power size={16} />
                )}
              </div>
              <div style={{ minWidth: 0 }}>
                <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                  {t('overview.currentOutbound')}
                </div>
                <div
                  style={{
                    fontSize: 13,
                    fontWeight: 700,
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                  }}
                >
                  {isRunning && primaryOutbound
                    ? `${primaryOutbound.groupName} → ${primaryOutbound.leaf}`
                    : t('overview.coreStoppedOutbound')}
                </div>
              </div>
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexShrink: 0 }}>
              {isRunning && primaryOutbound && <Badge tone="accent">{primaryOutbound.leafType}</Badge>}
              <ChevronRight size={16} color="var(--text-muted)" />
            </div>
          </button>

          <div className="bento-exit-ip-bar">
            <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0, flex: 1 }}>
              <Globe size={16} color="var(--accent)" />
              <div style={{ minWidth: 0 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                  <span
                    className="tabular"
                    style={{
                      fontWeight: 700,
                      fontSize: 14,
                      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace',
                    }}
                  >
                    {exitIp
                      ? maskExitIp
                        ? maskIpAddress(exitIp.ip)
                        : exitIp.ip
                      : probingIp
                        ? t('overview.checkingIp')
                        : '—'}
                  </span>
                  {exitIp && (
                    <Badge tone={exitIp.latencyMs < 500 ? 'success' : 'warning'}>
                      <span className="tabular">{exitIp.latencyMs} ms</span>
                    </Badge>
                  )}
                </div>
                <div
                  style={{
                    fontSize: 11,
                    color: 'var(--text-muted)',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                  }}
                >
                  {exitIp && (exitIp.country || exitIp.org)
                    ? [exitIp.country, exitIp.org].filter(Boolean).join(' · ')
                    : tr('Click probe to check exit IP & location', '点击右侧检测当前出口 IP 与归属地')}
                </div>
              </div>
            </div>

            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              {exitIp && (
                <Button
                  size="icon"
                  variant="outline"
                  title={maskExitIp ? t('overview.unmaskIp') : t('overview.maskIp')}
                  aria-label={maskExitIp ? t('overview.unmaskIp') : t('overview.maskIp')}
                  onClick={handleToggleMaskIp}
                >
                  {maskExitIp ? <EyeOff size={14} /> : <Eye size={14} />}
                </Button>
              )}
              <Button
                size="sm"
                variant="tonal"
                disabled={probingIp}
                onClick={() => void handleProbeExitIp()}
              >
                <RefreshCw size={13} />
                {probingIp ? t('overview.checkingIp') : t('overview.checkIp')}
              </Button>
            </div>
          </div>
        </section>

        {/* Row 1, Col 3: Download Speed Card */}
        <section className="bento-speed-card">
          <div>
            <div className="bento-speed-head">
              <div className="bento-info-title">
                <ArrowDown size={15} color="var(--download)" />
                <span>{t('overview.download')}</span>
              </div>
              <Badge tone="neutral">
                <span className="tabular">{totalDown > 0 ? formatBytes(totalDown) : '0 B'}</span>
              </Badge>
            </div>
            <div className="bento-speed-figure">
              <span className="bento-speed-value tabular" style={{ color: 'var(--download)' }}>
                {isRunning && latest ? downRate.value : '0'}
              </span>
              <span className="bento-speed-unit">
                {isRunning && latest ? downRate.unit : 'B/s'}
              </span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <SparklineChart
              values={downValues}
              colorVar="var(--download)"
              gradientId="bentoDownGrad"
              height={76}
            />
          </div>
        </section>

        {/* Row 1, Col 4: Upload Speed Card */}
        <section className="bento-speed-card">
          <div>
            <div className="bento-speed-head">
              <div className="bento-info-title">
                <ArrowUp size={15} color="var(--upload)" />
                <span>{t('overview.upload')}</span>
              </div>
              <Badge tone="neutral">
                <span className="tabular">{totalUp > 0 ? formatBytes(totalUp) : '0 B'}</span>
              </Badge>
            </div>
            <div className="bento-speed-figure">
              <span className="bento-speed-value tabular" style={{ color: 'var(--upload)' }}>
                {isRunning && latest ? upRate.value : '0'}
              </span>
              <span className="bento-speed-unit">
                {isRunning && latest ? upRate.unit : 'B/s'}
              </span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <SparklineChart
              values={upValues}
              colorVar="var(--upload)"
              gradientId="bentoUpGrad"
              height={76}
            />
          </div>
        </section>

        {/* Row 2, Span 2: Outbound Mode Bar */}
        <section className="bento-control-bar bento-span-2">
          <div className="bento-info-title">
            <Route size={16} color="var(--accent)" />
            <span>{t('overview.outboundMode')}</span>
          </div>
          <SegmentedControl
            value={currentMode}
            disabled={!isRunning || !coreConfig || busyAction === 'mode'}
            options={modeList.map((m) => ({
              value: m.toLowerCase(),
              label:
                m.toLowerCase() === 'rule'
                  ? t('overview.modeRule')
                  : m.toLowerCase() === 'global'
                    ? t('overview.modeGlobal')
                    : m.toLowerCase() === 'direct'
                      ? t('overview.modeDirect')
                      : m,
            }))}
            onChange={(val) => void setOutboundMode(val)}
          />
        </section>

        {/* Row 2, Col 3: System Proxy Takeover Tile */}
        <section className={`bento-takeover-tile ${systemProxy.enabled ? 'active' : ''}`}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
            <div className="bento-takeover-icon">
              <Shield size={16} />
            </div>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 13, fontWeight: 700 }}>{t('overview.systemProxy')}</div>
              <div
                className="tabular"
                style={{
                  fontSize: 11,
                  opacity: 0.8,
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {systemProxy.mode === 'pac' && systemProxy.pacUrl
                  ? 'PAC'
                  : `${systemProxy.host}:${systemProxy.port}`}
              </div>
            </div>
          </div>
          <Switch
            checked={systemProxy.enabled}
            disabled={busyAction === 'sysproxy'}
            label={t('overview.systemProxy')}
            onChange={(checked) => void toggleSystemProxy(checked)}
          />
        </section>

        {/* Row 2, Col 4: TUN Mode Takeover Tile */}
        <section className={`bento-takeover-tile ${tunStatus.enabled ? 'active' : ''}`}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
            <div className="bento-takeover-icon">
              <Network size={16} />
            </div>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 13, fontWeight: 700 }}>{t('overview.tunMode')}</div>
              <div
                style={{
                  fontSize: 11,
                  opacity: 0.8,
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
                title={tunStatus.detail ?? tunStatus.method}
              >
                {tunStatus.detail ?? tunStatus.method}
              </div>
            </div>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, flexShrink: 0 }}>
            {!tunStatus.elevated && tunStatus.available && (
              <Button
                size="sm"
                variant="tonal"
                disabled={busyAction === 'tun-priv'}
                onClick={() => void setupTunPrivilege()}
              >
                {tr('Setup', '提权')}
              </Button>
            )}
            <Switch
              checked={tunStatus.enabled}
              disabled={busyAction === 'tun' || !tunStatus.available}
              label={t('overview.tunMode')}
              onChange={(checked) => void toggleTun(checked)}
            />
          </div>
        </section>

        {/* Row 3, Col 1: Active Profile Quick Card */}
        <section className="bento-info-card">
          <div className="bento-info-head">
            <div className="bento-info-title">
              <FileCode2 size={15} color="var(--accent)" />
              <span>{t('overview.activeProfile')}</span>
            </div>
            <Button size="sm" variant="outline" onClick={() => setActiveTab('profiles')}>
              {t('overview.manageProfiles')}
            </Button>
          </div>

          {activeProfile ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                <select
                  aria-label={t('overview.activeProfile')}
                  style={{ flex: 1, minWidth: 0, fontSize: 12, fontWeight: 600 }}
                  disabled={busyAction === 'profile-switch'}
                  value={activeProfile.id}
                  onChange={(e) => void activateProfileQuick(e.target.value)}
                >
                  {profiles.map((p) => (
                    <option key={p.id} value={p.id}>
                      {p.name}
                    </option>
                  ))}
                </select>
                {activeProfile.source === 'subscription' && (
                  <Button
                    size="icon"
                    variant="outline"
                    disabled={busyAction === 'profile-refresh'}
                    title={t('overview.refresh')}
                    aria-label={t('overview.refresh')}
                    onClick={() => void refreshActiveSubscription(activeProfile.id)}
                  >
                    <RefreshCw size={13} />
                  </Button>
                )}
              </div>
              {subTotal > 0 ? (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                  <div
                    className="tabular"
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      fontSize: 11,
                      color: 'var(--text-muted)',
                    }}
                  >
                    <span>{formatBytes(subUsed)}</span>
                    <span>{formatBytes(subTotal)}</span>
                  </div>
                  <div
                    style={{
                      height: 5,
                      borderRadius: 999,
                      background: 'var(--surface-2)',
                      overflow: 'hidden',
                    }}
                  >
                    <div
                      style={{
                        width: `${subPct}%`,
                        height: '100%',
                        background: 'var(--accent)',
                      }}
                    />
                  </div>
                </div>
              ) : (
                <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                  {activeProfile.source === 'subscription'
                    ? tr('Subscription', '远程订阅')
                    : tr('Local YAML', '本地配置')}
                  {' · '}
                  <span className="tabular">{formatBytes(activeProfile.byteSize)}</span>
                </div>
              )}
            </div>
          ) : (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {t('overview.noActiveProfile')}
            </div>
          )}
        </section>

        {/* Row 3, Col 2: Intranet LAN Access & Proxy Env */}
        <section className="bento-info-card">
          <div className="bento-info-head">
            <div className="bento-info-title">
              <Wifi size={15} color="var(--accent)" />
              <span>{t('overview.lanAccess')}</span>
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <Button
                size="icon"
                variant="outline"
                title={t('overview.copyEnv')}
                aria-label={t('overview.copyEnv')}
                onClick={() => void handleCopyProxyEnv()}
              >
                <Copy size={13} />
              </Button>
              <Switch
                checked={Boolean(coreConfig?.['allow-lan'])}
                disabled={!isRunning || busyLan}
                label={t('overview.allowLan')}
                onChange={(next) => void handleToggleAllowLan(next)}
              />
            </div>
          </div>

          {lanIps.length > 0 ? (
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
              {lanIps.slice(0, 3).map((ip) => (
                <Button
                  key={ip}
                  size="sm"
                  variant="outline"
                  title={tr(`Copy http://${ip}:${proxyPort}`, `复制 http://${ip}:${proxyPort}`)}
                  onClick={() => void handleCopyLanUrl(ip)}
                >
                  <Copy size={11} />
                  <span className="tabular">
                    {ip}:{proxyPort}
                  </span>
                </Button>
              ))}
            </div>
          ) : (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {tr('No active LAN IPv4 interfaces detected.', '未检测到可用的局域网 IPv4 地址。')}
            </div>
          )}
        </section>

        {/* Row 3, Col 3: Memory Sparkline & Controller Card */}
        <section className="bento-info-card">
          <div className="bento-info-head">
            <div className="bento-info-title">
              <Cpu size={15} color="var(--accent)" />
              <span>{t('overview.memory')}</span>
            </div>
            <Button
              size="icon"
              variant="outline"
              title={t('overview.openWebPanel')}
              aria-label={t('overview.openWebPanel')}
              onClick={handleOpenWebPanel}
            >
              <ExternalLink size={13} />
            </Button>
          </div>

          <div>
            <div className="tabular" style={{ fontSize: 20, fontWeight: 800 }}>
              {memoryInUse > 0 ? formatBytes(memoryInUse) : '—'}
            </div>
            <div style={{ height: 34, marginTop: 4 }}>
              <SparklineChart
                values={memorySamples}
                colorVar="var(--accent)"
                gradientId="bentoMemGrad"
                height={34}
                minScale={32 * 1024 * 1024}
              />
            </div>
          </div>

          <div
            className="tabular"
            style={{
              fontSize: 11,
              color: controllerError ? 'var(--danger)' : 'var(--text-muted)',
              overflow: 'hidden',
              textOverflow: 'ellipsis',
              whiteSpace: 'nowrap',
            }}
            title={controllerError ?? `${controller.host}:${controller.port}`}
          >
            {controllerError ?? `${controller.host}:${controller.port} (${formatControllerSource(controller.source)})`}
          </div>
        </section>

        {/* Row 3, Col 4: Active Connections & Proxy Groups Summary */}
        <section className="bento-info-card">
          <div className="bento-info-head">
            <div className="bento-info-title">
              <Layers size={15} color="var(--accent)" />
              <span>{t('overview.groupsSummary')}</span>
            </div>
            <button
              type="button"
              className="m-btn m-btn-sm m-btn-tonal"
              onClick={() => setActiveTab('connections')}
            >
              <Activity size={12} />
              <span className="tabular">{connectionsCount}</span>
            </button>
          </div>

          {isRunning && topGroups.length > 0 ? (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
              {topGroups.slice(0, 3).map((g) => (
                <button
                  key={g.name}
                  type="button"
                  className="bento-group-row"
                  onClick={() => setActiveTab('proxies')}
                >
                  <span style={{ fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {g.name}
                  </span>
                  <span
                    style={{
                      color: 'var(--text-muted)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                      maxWidth: '52%',
                    }}
                  >
                    {g.now}
                  </span>
                </button>
              ))}
            </div>
          ) : (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isRunning
                ? t('proxies.none')
                : tr('Start core to inspect groups and connections.', '启动内核后显示策略组与连接摘要。')}
            </div>
          )}
        </section>

        {/* Row 4, Full Span: Connectivity Matrix */}
        <section className="bento-info-card" style={{ gridColumn: '1 / -1' }}>
          <div className="bento-info-head">
            <div className="bento-info-title">
              <Network size={15} color="var(--accent)" />
              <span>{t('overview.connectivityMatrix', tr('Connectivity Matrix', '连通性测试'))}</span>
            </div>
            <Button
              size="sm"
              variant="tonal"
              disabled={probingConnectivity}
              onClick={() => void handleProbeConnectivity()}
            >
              <RefreshCw size={13} />
              {probingConnectivity
                ? t('overview.checkingConnectivity', tr('Testing...', '测试中...'))
                : t('overview.checkConnectivity', tr('Test Connectivity', '测试连通性'))}
            </Button>
          </div>

          {connectivityResults.length > 0 ? (
            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 10 }}>
              {connectivityResults.map((item) => (
                <div
                  key={item.name}
                  title={item.error ?? item.url}
                  style={{
                    display: 'inline-flex',
                    alignItems: 'center',
                    gap: 8,
                    padding: '6px 12px',
                    borderRadius: 12,
                    background: 'var(--surface-2)',
                    fontSize: 12,
                  }}
                >
                  <span
                    style={{
                      width: 8,
                      height: 8,
                      borderRadius: '50%',
                      flexShrink: 0,
                      background: item.ok ? 'var(--success)' : 'var(--danger)',
                    }}
                  />
                  <span style={{ fontWeight: 600 }}>{item.name}</span>
                  <span
                    className="tabular"
                    style={{
                      color: item.ok ? 'var(--text-muted)' : 'var(--danger)',
                      maxWidth: 200,
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {item.latencyMs != null && item.ok
                      ? `${item.latencyMs} ms`
                      : (item.error ??
                        (item.latencyMs != null ? `${item.latencyMs} ms` : t('status.error')))}
                  </span>
                </div>
              ))}
            </div>
          ) : (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {t(
                'overview.connectivityHint',
                tr(
                  'Click "Test Connectivity" to probe Google, GitHub, Cloudflare, and Apple.',
                  '点击“测试连通性”以探测 Google、GitHub、Cloudflare 与 Apple 的可达性与延迟。'
                )
              )}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
