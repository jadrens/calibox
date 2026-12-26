import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Activity,
  AlertCircle,
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Copy,
  FileCode2,
  FilePlus2,
  Globe,
  Play,
  RefreshCw,
  RotateCcw,
  Shield,
  Square,
  Wifi,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, CardHeader, Segmented, Sparkline, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  apiConfigAtom,
  coreStatusAtom,
  memorySampleAtom,
  notify,
  outboundModeAtom,
  platformInfoAtom,
  systemProxyStatusAtom,
  trafficHistoryAtom,
  tunStatusAtom,
  warningsAtom,
} from '~/store/app';
import type { ConnectivityTargetResult, OutboundIpInfo, ProfileMeta } from '~/types/ipc';
import {
  formatBytes,
  formatDuration,
  formatHumanWarning,
  formatProfileSource,
  formatSpeedParts,
  formatTunStackLabel,
} from '~/utils/format';

export function OverviewPage() {
  const { isZh } = useI18n();
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const [mode, setMode] = useAtom(outboundModeAtom);
  const platformInfo = useAtomValue(platformInfoAtom);
  const [sysProxy, setSysProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const trafficHistory = useAtomValue(trafficHistoryAtom);
  const memory = useAtomValue(memorySampleAtom);
  const warnings = useAtomValue(warningsAtom);
  const setActiveTab = useSetAtom(activeTabAtom);

  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [profilesLoaded, setProfilesLoaded] = useState(false);
  const [busyPower, setBusyPower] = useState(false);
  const [busyProxy, setBusyProxy] = useState(false);
  const [busyTun, setBusyTun] = useState(false);
  const [exitIp, setExitIp] = useState<OutboundIpInfo | null>(null);
  const [probingIp, setProbingIp] = useState(false);
  const [lanIps, setLanIps] = useState<string[]>([]);
  const [connTargets, setConnTargets] = useState<ConnectivityTargetResult[]>([]);
  const [probingConn, setProbingConn] = useState(false);

  const isRunning = coreStatus.state === 'running';
  const isError = coreStatus.state === 'error';
  const latestTraffic = trafficHistory[trafficHistory.length - 1] ?? { up: 0, down: 0 };
  const downParts = formatSpeedParts(latestTraffic.down);
  const upParts = formatSpeedParts(latestTraffic.up);

  const loadLocalOverviewData = useCallback(async () => {
    void tauriApi
      .listProfiles()
      .then((list) => {
        setProfiles(list ?? []);
        setProfilesLoaded(true);
      })
      .catch(() => setProfilesLoaded(true));
    void tauriApi
      .getLanIps()
      .then((ips) => setLanIps(ips ?? []))
      .catch(() => {});
  }, []);

  useEffect(() => {
    void loadLocalOverviewData();
    const handler = () => {
      void loadLocalOverviewData();
      void tauriApi.getCoreStatus().then(setCoreStatus).catch(() => {});
    };
    window.addEventListener('calibox:refresh', handler);
    return () => window.removeEventListener('calibox:refresh', handler);
  }, [loadLocalOverviewData, setCoreStatus]);

  const handlePower = async () => {
    setBusyPower(true);
    try {
      const next = isRunning ? await tauriApi.stopCore() : await tauriApi.startCore();
      setCoreStatus(next);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyPower(false);
    }
  };

  const handleRestart = async () => {
    setBusyPower(true);
    try {
      const next = await tauriApi.restartCore();
      setCoreStatus(next);
      if (next.startedAt !== coreStatus.startedAt) {
        notify(isZh ? '内核已重启' : 'Core restarted', 'success');
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyPower(false);
    }
  };

  const handleModeChange = async (nextMode: 'rule' | 'global' | 'direct') => {
    setMode(nextMode);
    if (!isRunning) return;
    try {
      await caliboxApi.patchConfigs(apiConfig, { mode: nextMode });
      await tauriApi.syncOutboundMode(nextMode);
      const modeName = isZh
        ? nextMode === 'rule'
          ? '规则'
          : nextMode === 'global'
            ? '全局'
            : '直连'
        : nextMode;
      notify(isZh ? `已切换为${modeName}模式` : `Switched to ${modeName} mode`, 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleToggleSysProxy = async (next: boolean) => {
    setBusyProxy(true);
    try {
      const st = await tauriApi.setSystemProxy(next);
      setSysProxy(st);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyProxy(false);
    }
  };

  const handleToggleTun = async (next: boolean) => {
    setBusyTun(true);
    try {
      const st = await tauriApi.setTunEnabled(next);
      setTunStatus(st);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyTun(false);
    }
  };

  const handleAuthorizeTun = async () => {
    setBusyTun(true);
    try {
      const st = await tauriApi.prepareTunPrivilege();
      setTunStatus(st);
      if (!st.privilegeReady) throw new Error(st.hint);
      if (isRunning) setCoreStatus(await tauriApi.restartCore());
      notify(isZh ? '内核权限已就绪' : 'Core privileges configured', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyTun(false);
    }
  };

  const handleSwitchProfile = async (id: string) => {
    try {
      await tauriApi.activateProfile(id);
      await loadLocalOverviewData();
      const st = await tauriApi.getCoreStatus();
      setCoreStatus(st);
      notify(isZh ? '配置已切换' : 'Profile switched', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleProbeIp = async () => {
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

  const handleProbeConnectivity = async () => {
    setProbingConn(true);
    try {
      setConnTargets(await tauriApi.probeConnectivity());
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setProbingConn(false);
    }
  };

  const handleCopyEnv = async () => {
    try {
      const cmd = await tauriApi.getProxyEnvCommand();
      await navigator.clipboard?.writeText(cmd);
      notify(isZh ? '已复制终端代理环境变量命令' : 'Copied proxy environment command', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const activeProfile = profiles.find((p) => p.active);
  const noProfiles = profilesLoaded && profiles.length === 0 && !coreStatus.activeProfileId;
  const platformName = platformInfo?.platform;
  const isWindows = platformName === 'windows';
  const isLinux = platformName === 'linux';

  const formattedWarnings = warnings.map((w) => formatHumanWarning(w, platformName, isZh));
  const showWarningAuthButton =
    tunStatus.supported &&
    !tunStatus.privilegeReady &&
    (isWindows || isLinux) &&
    formattedWarnings.some((fw) => fw.canAuthorize);

  const isServiceOutdated =
    isWindows &&
    (tunStatus.capabilities.includes('service-outdated') ||
      Boolean(tunStatus.serviceInstalled && !tunStatus.privilegeReady));

  const authorizeButtonLabel = isWindows
    ? isServiceOutdated
      ? isZh
        ? '重新授权服务'
        : 'Re-authorize Service'
      : isZh
        ? '授权内核服务'
        : 'Authorize Core Service'
    : isZh
      ? '授权网络权限'
      : 'Grant Network Privileges';

  const renderPrimaryStateHero = () => {
    if (noProfiles) {
      return (
        <div className="bento-state-banner bento-span-4">
          <div style={{ display: 'flex', alignItems: 'flex-start', gap: 14, minWidth: 0, flex: 1 }}>
            <div className="m-card-icon">
              <FilePlus2 size={18} />
            </div>
            <div style={{ minWidth: 0 }}>
              <h2 style={{ margin: 0, fontSize: 17, fontWeight: 700 }}>
                {isZh ? '尚未添加配置文件' : 'No profile configured'}
              </h2>
              <p style={{ margin: '4px 0 0', fontSize: 13, color: 'var(--text-muted)' }}>
                {isZh
                  ? '添加订阅链接或导入本地配置文件后，即可启动代理内核并分流网络流量。'
                  : 'Add a subscription URL or import a local YAML file to start routing network traffic.'}
              </p>
            </div>
          </div>
          <Button variant="primary" onClick={() => setActiveTab('profiles')}>
            <FilePlus2 size={14} />
            {isZh ? '添加配置' : 'Add Profile'}
          </Button>
        </div>
      );
    }

    if (isError) {
      return (
        <div className="bento-state-banner error bento-span-4">
          <div style={{ display: 'flex', alignItems: 'flex-start', gap: 14, minWidth: 0, flex: 1 }}>
            <div className="m-card-icon" style={{ color: 'var(--danger)' }}>
              <AlertCircle size={18} />
            </div>
            <div style={{ minWidth: 0, flex: 1 }}>
              <h2 style={{ margin: 0, fontSize: 17, fontWeight: 700 }}>
                {isZh ? '内核启动失败' : 'Core failed to start'}
              </h2>
              <p style={{ margin: '4px 0 0', fontSize: 13, color: 'var(--text-muted)' }}>
                {isZh
                  ? '请按下面的提示处理后重新启动。'
                  : 'Fix the problem below, then start again.'}
              </p>
              {coreStatus.error && (
                <div className="code-block" style={{ marginTop: 10, maxHeight: 90, fontSize: 11.5 }}>
                  {coreStatus.error}
                </div>
              )}
            </div>
          </div>
          <Button variant="primary" onClick={() => setActiveTab('profiles')}>
            <FileCode2 size={14} />
            {isZh ? '检查配置' : 'Inspect Profile'}
          </Button>
        </div>
      );
    }

    if (!isRunning) {
      const profileTitle =
        activeProfile?.name || coreStatus.activeProfileName || (isZh ? '默认配置' : 'Active Profile');
      return (
        <div className="bento-state-banner bento-span-4">
          <div style={{ display: 'flex', alignItems: 'flex-start', gap: 14, minWidth: 0, flex: 1 }}>
            <div className="m-card-icon">
              <Play size={17} />
            </div>
            <div style={{ minWidth: 0 }}>
              <h2 style={{ margin: 0, fontSize: 17, fontWeight: 700 }}>
                {isZh ? '内核未运行' : 'Core is not running'}
              </h2>
              <p style={{ margin: '4px 0 0', fontSize: 13, color: 'var(--text-muted)' }}>
                {isZh
                  ? `当前已选配置「${profileTitle}」，启动内核后即可使系统代理与路由规则生效。`
                  : `Profile "${profileTitle}" is selected. Start the core to enable proxy routing.`}
              </p>
            </div>
          </div>
          <Button variant="primary" disabled={busyPower} onClick={() => void handlePower()}>
            <Play size={14} />
            {isZh ? '启动内核' : 'Start Core'}
          </Button>
        </div>
      );
    }

    return (
      <>
        {/* Running Hero Card */}
        <div className="bento-hero-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
            <div style={{ minWidth: 0 }}>
              <h2
                style={{
                  margin: 0,
                  fontSize: 19,
                  fontWeight: 700,
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {activeProfile?.name || coreStatus.activeProfileName || (isZh ? '默认配置' : 'Active Profile')}
              </h2>
              <div
                className="tabular"
                style={{ display: 'flex', flexWrap: 'wrap', gap: 8, marginTop: 5, fontSize: 12, color: 'var(--text-muted)' }}
              >
                {coreStatus.uptimeSecs > 0 && (
                  <span className="nowrap">
                    {isZh ? '已运行 ' : 'Uptime '}
                    {formatDuration(coreStatus.uptimeSecs, isZh)}
                  </span>
                )}
                {memory.inuse > 0 && (
                  <span className="nowrap">
                    {coreStatus.uptimeSecs > 0 ? '· ' : ''}
                    {isZh ? '内存 ' : 'Memory '}
                    {formatBytes(memory.inuse)}
                  </span>
                )}
              </div>
            </div>
            <div style={{ display: 'flex', gap: 6, flexShrink: 0 }}>
              <Button
                size="icon"
                variant="outline"
                disabled={busyPower}
                onClick={() => void handleRestart()}
                title={isZh ? '重启内核' : 'Restart core'}
                aria-label={isZh ? '重启内核' : 'Restart core'}
              >
                <RotateCcw size={15} />
              </Button>
              <Button
                variant="outline"
                disabled={busyPower}
                title={isZh ? '停止内核' : 'Stop core'}
                aria-label={isZh ? '停止内核' : 'Stop core'}
                onClick={() => void handlePower()}
              >
                <Square size={13} />
                {isZh ? '停止' : 'Stop'}
              </Button>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
            <Segmented
              value={mode}
              ariaLabel={isZh ? '路由模式' : 'Outbound mode'}
              onChange={(m) => void handleModeChange(m)}
              options={[
                { value: 'rule', label: isZh ? '规则' : 'Rule' },
                { value: 'global', label: isZh ? '全局' : 'Global' },
                { value: 'direct', label: isZh ? '直连' : 'Direct' },
              ]}
            />
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12 }}>
              <span className="tabular" style={{ color: 'var(--text-muted)' }}>
                {exitIp
                  ? `${exitIp.ip}${exitIp.country ? ` · ${exitIp.country}` : ''} (${exitIp.latencyMs} ms)`
                  : isZh
                    ? '出口地址未检测'
                    : 'Exit IP not checked'}
              </span>
              <Button size="sm" variant="outline" disabled={probingIp} onClick={() => void handleProbeIp()}>
                <RefreshCw size={12} />
                {isZh ? '检测' : 'Check'}
              </Button>
            </div>
          </div>
        </div>

        {/* Download Speed */}
        <div className="bento-speed-card">
          <div>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                color: 'var(--text-muted)',
                fontSize: 12,
                gap: 6,
              }}
            >
              <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                <ArrowDown size={14} color="var(--download)" />
                {isZh ? '下行速率' : 'Download'}
              </span>
              <span className="tabular nowrap">{formatBytes(latestTraffic.downTotal ?? 0)}</span>
            </div>
            <div className="nowrap" style={{ display: 'flex', alignItems: 'baseline', gap: 5, marginTop: 6 }}>
              <span className="bento-speed-value tabular">{downParts.value}</span>
              <span style={{ fontSize: 12, color: 'var(--text-muted)', fontWeight: 600 }}>
                {downParts.unit}
              </span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <Sparkline values={trafficHistory.map((s) => s.down)} color="var(--download)" />
          </div>
        </div>

        {/* Upload Speed */}
        <div className="bento-speed-card">
          <div>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                alignItems: 'center',
                color: 'var(--text-muted)',
                fontSize: 12,
                gap: 6,
              }}
            >
              <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                <ArrowUp size={14} color="var(--upload)" />
                {isZh ? '上行速率' : 'Upload'}
              </span>
              <span className="tabular nowrap">{formatBytes(latestTraffic.upTotal ?? 0)}</span>
            </div>
            <div className="nowrap" style={{ display: 'flex', alignItems: 'baseline', gap: 5, marginTop: 6 }}>
              <span className="bento-speed-value tabular">{upParts.value}</span>
              <span style={{ fontSize: 12, color: 'var(--text-muted)', fontWeight: 600 }}>
                {upParts.unit}
              </span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <Sparkline values={trafficHistory.map((s) => s.up)} color="var(--upload)" />
          </div>
        </div>
      </>
    );
  };

  return (
    <div className="app-page-inner">
      <div className="bento-grid">
        {renderPrimaryStateHero()}

        {/* System Proxy Tile */}
        {(() => {
          const sysProxyActive = isRunning && (sysProxy.active ?? sysProxy.enabled);
          const sysProxyPending = !isRunning && sysProxy.enabled;
          return (
            <div className={`bento-takeover-tile bento-span-2 ${sysProxyActive ? 'active' : ''}`}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
                <div className="bento-takeover-icon">
                  <Globe size={17} />
                </div>
                <div style={{ minWidth: 0 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600, fontSize: 14 }}>
                    <span>{isZh ? '系统代理' : 'System Proxy'}</span>
                    {sysProxyPending && (
                      <Badge>{isZh ? '启动后生效' : 'Active on start'}</Badge>
                    )}
                  </div>
                  <div className="tabular" style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                    {sysProxy.mode === 'pac'
                      ? isZh
                        ? '自动代理脚本'
                        : 'PAC Script'
                      : isZh
                        ? '手动代理'
                        : 'Manual'}{' '}
                    · {sysProxy.host}:{sysProxy.port}
                  </div>
                </div>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                <Button
                  size="sm"
                  variant="outline"
                  title={isZh ? '复制终端代理环境变量命令' : 'Copy terminal proxy environment command'}
                  onClick={() => void handleCopyEnv()}
                >
                  <Copy size={12} />
                  {isZh ? '终端命令' : 'Copy Env'}
                </Button>
                <Switch
                  checked={sysProxy.enabled}
                  pending={sysProxyPending}
                  disabled={busyProxy}
                  title={
                    sysProxyPending
                      ? isZh
                        ? '已开启，启动内核后自动生效'
                        : 'Enabled; takes effect when core starts'
                      : undefined
                  }
                  ariaLabel={isZh ? '开启或关闭系统代理' : 'Toggle system proxy'}
                  onChange={(v) => void handleToggleSysProxy(v)}
                />
              </div>
            </div>
          );
        })()}

        {/* Virtual Adapter (TUN) Tile */}
        {(() => {
          const tunActive = isRunning && tunStatus.enabled;
          const tunPending = !isRunning && tunStatus.enabled;
          return (
            <div className={`bento-takeover-tile bento-span-2 ${tunActive ? 'active' : ''}`}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
                <div className="bento-takeover-icon">
                  <Shield size={17} />
                </div>
                <div style={{ minWidth: 0 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 600, fontSize: 14 }}>
                    <span>{isZh ? '虚拟网卡' : 'Virtual Adapter (TUN)'}</span>
                    {tunPending && (
                      <Badge>{isZh ? '启动后生效' : 'Active on start'}</Badge>
                    )}
                    {!tunStatus.privilegeReady && (
                      <Badge tone="warning">
                        {isServiceOutdated
                          ? isZh
                            ? '需重新授权'
                            : 'Re-auth Required'
                          : isZh
                            ? '需授权'
                            : 'Needs Auth'}
                      </Badge>
                    )}
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {formatTunStackLabel(tunStatus.stack, isZh)} · {tunStatus.device}
                  </div>
                </div>
              </div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexShrink: 0 }}>
                {tunStatus.supported && !tunStatus.privilegeReady && (isWindows || isLinux) && (
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={busyTun}
                    onClick={() => void handleAuthorizeTun()}
                  >
                    {authorizeButtonLabel}
                  </Button>
                )}
                <Switch
                  checked={tunStatus.enabled}
                  pending={tunPending}
                  disabled={busyTun || !tunStatus.supported}
                  title={
                    tunPending
                      ? isZh
                        ? '已开启，启动内核后自动生效'
                        : 'Enabled; takes effect when core starts'
                      : undefined
                  }
                  ariaLabel={isZh ? '开启或关闭虚拟网卡' : 'Toggle virtual adapter'}
                  onChange={(v) => void handleToggleTun(v)}
                />
              </div>
            </div>
          );
        })()}

        {/* Active Profile Switcher */}
        <div className="bento-info-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', minHeight: 32 }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 600, fontSize: 13.5 }}>
              <FileCode2 size={15} />
              {isZh ? '当前配置' : 'Active Profile'}
            </span>
            {profiles.length > 0 && (
              <Button size="sm" variant="outline" onClick={() => setActiveTab('profiles')}>
                {isZh ? '管理' : 'Manage'}
              </Button>
            )}
          </div>
          {profiles.length > 0 ? (
            <select
              aria-label={isZh ? '切换当前配置' : 'Select active profile'}
              value={activeProfile?.id ?? ''}
              onChange={(e) => void handleSwitchProfile(e.target.value)}
            >
              {profiles.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} ({formatProfileSource(p.source, isZh)})
                </option>
              ))}
            </select>
          ) : (
            <div style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
              {isZh ? '尚未导入配置文件，请先在上方添加配置。' : 'No profiles imported yet. Add a profile above to begin.'}
            </div>
          )}
        </div>

        {/* LAN Access */}
        <div className="bento-info-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 600, fontSize: 13.5 }}>
              <Wifi size={15} />
              {isZh ? '本地与局域网入口' : 'Local & LAN Endpoints'}
            </span>
            <Badge className="tabular">
              {isZh ? `混合端口 :${coreStatus.proxyPort}` : `Mixed :${coreStatus.proxyPort}`}
            </Badge>
          </div>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
            <Badge className="tabular">127.0.0.1:{coreStatus.proxyPort}</Badge>
            {lanIps.map((ip) => (
              <Badge key={ip} className="tabular">
                {ip}:{coreStatus.proxyPort}
              </Badge>
            ))}
          </div>
        </div>

        {/* Human-Readable Warnings Banner */}
        {formattedWarnings.length > 0 && (
          <Card id="overview-warnings-card" className="bento-span-4">
            <CardHeader
              icon={<AlertTriangle size={16} />}
              title={
                isZh
                  ? `运行提醒（${formattedWarnings.length}）`
                  : `Runtime Notices (${formattedWarnings.length})`
              }
              action={
                showWarningAuthButton ? (
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={busyTun}
                    onClick={() => void handleAuthorizeTun()}
                  >
                    {authorizeButtonLabel}
                  </Button>
                ) : undefined
              }
            />
            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              {formattedWarnings.map((fw, idx) => (
                <div
                  key={`${fw.title}-${idx}`}
                  style={{
                    padding: '9px 12px',
                    borderRadius: 10,
                    background: 'var(--surface-low)',
                    border: '1px solid var(--border)',
                    fontSize: 12.5,
                    lineHeight: 1.5,
                  }}
                >
                  <div style={{ fontWeight: 600 }}>{fw.title}</div>
                  <div style={{ color: 'var(--text-muted)', marginTop: 2 }}>{fw.description}</div>
                </div>
              ))}
            </div>
          </Card>
        )}

        {/* Connectivity Check */}
        <Card className="bento-span-4">
          <CardHeader
            icon={<Activity size={16} />}
            title={isZh ? '网络连通性检测' : 'Connectivity Check'}
            action={
              <Button
                size="sm"
                variant="outline"
                disabled={probingConn}
                onClick={() => void handleProbeConnectivity()}
              >
                <RefreshCw size={12} />
                {probingConn
                  ? isZh
                    ? '检测中…'
                    : 'Checking...'
                  : isZh
                    ? '开始检测'
                    : 'Run Check'}
              </Button>
            }
          />
          {connTargets.length === 0 ? (
            <div style={{ fontSize: 12.5, color: 'var(--text-muted)' }}>
              {isZh
                ? '通过当前代理端口并发测试常用海外与国内站点是否连通及响应延迟。'
                : 'Test reachability and latency to common sites through the active proxy port.'}
            </div>
          ) : (
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(185px, 1fr))', gap: 10 }}>
              {connTargets.map((item) => (
                <div
                  key={item.name}
                  style={{
                    padding: '9px 12px',
                    borderRadius: 10,
                    background: 'var(--surface-low)',
                    border: '1px solid var(--border)',
                    display: 'flex',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    gap: 8,
                  }}
                >
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontWeight: 600, fontSize: 13 }}>{item.name}</div>
                    <div className="tabular" style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
                      {item.status
                        ? `${isZh ? '状态码 ' : 'HTTP '}${item.status}`
                        : isZh
                          ? '连接超时或失败'
                          : item.error || 'Connection failed'}
                    </div>
                  </div>
                  <Badge tone={item.ok ? 'success' : 'danger'}>
                    {item.ok && item.latencyMs !== null
                      ? `${item.latencyMs} ms`
                      : isZh
                        ? '失败'
                        : 'Failed'}
                  </Badge>
                </div>
              ))}
            </div>
          )}
        </Card>
      </div>
    </div>
  );
}
