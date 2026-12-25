import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Activity,
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Copy,
  FileCode2,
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
  systemProxyStatusAtom,
  trafficHistoryAtom,
  tunStatusAtom,
  warningsAtom,
} from '~/store/app';
import type { ConnectivityTargetResult, OutboundIpInfo, ProfileMeta } from '~/types/ipc';
import { formatBytes, formatDuration, formatSpeedParts } from '~/utils/format';

export function OverviewPage() {
  const { isZh } = useI18n();
  const [coreStatus, setCoreStatus] = useAtom(coreStatusAtom);
  const apiConfig = useAtomValue(apiConfigAtom);
  const [sysProxy, setSysProxy] = useAtom(systemProxyStatusAtom);
  const [tunStatus, setTunStatus] = useAtom(tunStatusAtom);
  const trafficHistory = useAtomValue(trafficHistoryAtom);
  const memory = useAtomValue(memorySampleAtom);
  const warnings = useAtomValue(warningsAtom);
  const setActiveTab = useSetAtom(activeTabAtom);

  const [mode, setMode] = useState<'rule' | 'global' | 'direct'>('rule');
  const [profiles, setProfiles] = useState<ProfileMeta[]>([]);
  const [busyPower, setBusyPower] = useState(false);
  const [busyProxy, setBusyProxy] = useState(false);
  const [busyTun, setBusyTun] = useState(false);
  const [exitIp, setExitIp] = useState<OutboundIpInfo | null>(null);
  const [probingIp, setProbingIp] = useState(false);
  const [lanIps, setLanIps] = useState<string[]>([]);
  const [connTargets, setConnTargets] = useState<ConnectivityTargetResult[]>([]);
  const [probingConn, setProbingConn] = useState(false);

  const isRunning = coreStatus.state === 'running';
  const latestTraffic = trafficHistory[trafficHistory.length - 1] ?? { up: 0, down: 0 };
  const downParts = formatSpeedParts(latestTraffic.down);
  const upParts = formatSpeedParts(latestTraffic.up);

  const refreshData = useCallback(async () => {
    void tauriApi.listProfiles().then(setProfiles).catch(() => {});
    void tauriApi.getLanIps().then(setLanIps).catch(() => {});
    void tauriApi.getCoreStatus().then(setCoreStatus).catch(() => {});
    if (isRunning) {
      void caliboxApi
        .getConfigs(apiConfig)
        .then((cfg) => {
          const m = String(cfg.mode ?? 'rule').toLowerCase();
          if (m === 'rule' || m === 'global' || m === 'direct') setMode(m);
        })
        .catch(() => {});
    }
  }, [apiConfig, isRunning, setCoreStatus]);

  useEffect(() => {
    void refreshData();
    const handler = () => void refreshData();
    window.addEventListener('calibox:refresh', handler);
    return () => window.removeEventListener('calibox:refresh', handler);
  }, [refreshData]);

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
      notify(isZh ? '内核已重启' : 'Core restarted', 'success');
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
      notify(isZh ? `已切换至 ${nextMode} 模式` : `Switched to ${nextMode} mode`, 'success');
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
      notify(isZh ? '权限授权已完成' : 'Privileges updated', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyTun(false);
    }
  };

  const handleSwitchProfile = async (id: string) => {
    try {
      await tauriApi.activateProfile(id);
      await refreshData();
      notify(isZh ? '配置已切换并重载' : 'Profile activated', 'success');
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
      notify(isZh ? '已复制终端代理命令' : 'Copied proxy env command', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const activeProfile = profiles.find((p) => p.active);

  return (
    <div className="app-page-inner">
      <div className="bento-grid">
        {/* Hero Card */}
        <div className="bento-hero-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
            <div>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                <Badge tone={isRunning ? 'success' : coreStatus.state === 'error' ? 'danger' : 'default'}>
                  {isRunning ? (isZh ? '运行中' : 'Running') : coreStatus.state === 'error' ? (isZh ? '异常' : 'Error') : (isZh ? '已停止' : 'Stopped')}
                </Badge>
                {coreStatus.pid && <Badge>PID {coreStatus.pid}</Badge>}
                {isRunning && coreStatus.uptimeSecs > 0 && (
                  <Badge>{formatDuration(coreStatus.uptimeSecs)}</Badge>
                )}
                {memory.inuse > 0 && <Badge>{formatBytes(memory.inuse)}</Badge>}
              </div>
              <h2 style={{ margin: '10px 0 4px', fontSize: 20, fontWeight: 700 }}>
                {activeProfile?.name || (isZh ? '未选择配置' : 'No active profile')}
              </h2>
              <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                {coreStatus.binaryPath || 'calibox-core'}
              </div>
            </div>
            <div style={{ display: 'flex', gap: 8, flexShrink: 0 }}>
              {isRunning && (
                <Button size="icon" variant="outline" disabled={busyPower} onClick={() => void handleRestart()} title={isZh ? '重启内核' : 'Restart'}>
                  <RotateCcw size={16} />
                </Button>
              )}
              <Button variant={isRunning ? 'danger' : 'primary'} disabled={busyPower} onClick={() => void handlePower()}>
                {isRunning ? <Square size={14} /> : <Play size={14} />}
                {isRunning ? (isZh ? '停止' : 'Stop') : (isZh ? '启动' : 'Start')}
              </Button>
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, flexWrap: 'wrap' }}>
            <Segmented
              value={mode}
              onChange={(m) => void handleModeChange(m)}
              options={[
                { value: 'rule', label: isZh ? '规则' : 'Rule' },
                { value: 'global', label: isZh ? '全局' : 'Global' },
                { value: 'direct', label: isZh ? '直连' : 'Direct' },
              ]}
            />
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 12 }}>
              <span style={{ color: 'var(--text-muted)' }}>
                {exitIp
                  ? `${exitIp.ip}${exitIp.country ? ` · ${exitIp.country}` : ''} (${exitIp.latencyMs}ms)`
                  : isZh
                    ? '出口 IP 未探测'
                    : 'Exit IP not probed'}
              </span>
              <Button size="sm" variant="outline" disabled={probingIp} onClick={() => void handleProbeIp()}>
                <RefreshCw size={12} />
                {isZh ? '探测' : 'Probe'}
              </Button>
            </div>
          </div>
        </div>

        {/* Download Speed */}
        <div className="bento-speed-card">
          <div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', color: 'var(--text-muted)', fontSize: 12 }}>
              <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                <ArrowDown size={14} color="var(--download)" />
                {isZh ? '下行速率' : 'Download'}
              </span>
              <span className="tabular">{formatBytes(latestTraffic.downTotal ?? 0)}</span>
            </div>
            <div style={{ display: 'flex', alignItems: 'baseline', gap: 5, marginTop: 6 }}>
              <span className="bento-speed-value tabular">{downParts.value}</span>
              <span style={{ fontSize: 12, color: 'var(--text-muted)', fontWeight: 600 }}>{downParts.unit}</span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <Sparkline values={trafficHistory.map((s) => s.down)} color="#0284c7" />
          </div>
        </div>

        {/* Upload Speed */}
        <div className="bento-speed-card">
          <div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', color: 'var(--text-muted)', fontSize: 12 }}>
              <span style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
                <ArrowUp size={14} color="var(--upload)" />
                {isZh ? '上行速率' : 'Upload'}
              </span>
              <span className="tabular">{formatBytes(latestTraffic.upTotal ?? 0)}</span>
            </div>
            <div style={{ display: 'flex', alignItems: 'baseline', gap: 5, marginTop: 6 }}>
              <span className="bento-speed-value tabular">{upParts.value}</span>
              <span style={{ fontSize: 12, color: 'var(--text-muted)', fontWeight: 600 }}>{upParts.unit}</span>
            </div>
          </div>
          <div className="bento-speed-chart">
            <Sparkline values={trafficHistory.map((s) => s.up)} color="#7c3aed" />
          </div>
        </div>

        {/* System Proxy Tile */}
        <div className={`bento-takeover-tile bento-span-2 ${sysProxy.enabled ? 'active' : ''}`}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
            <div className="bento-takeover-icon">
              <Globe size={18} />
            </div>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontWeight: 700, fontSize: 14 }}>
                {isZh ? '系统代理' : 'System Proxy'}
              </div>
              <div style={{ fontSize: 12, opacity: 0.8 }}>
                {sysProxy.mode.toUpperCase()} · {sysProxy.host}:{sysProxy.port}
              </div>
            </div>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <Button size="sm" variant="outline" onClick={() => void handleCopyEnv()}>
              <Copy size={12} />
              ENV
            </Button>
            <Switch checked={sysProxy.enabled} disabled={busyProxy} onChange={(v) => void handleToggleSysProxy(v)} />
          </div>
        </div>

        {/* TUN Mode Tile */}
        <div className={`bento-takeover-tile bento-span-2 ${tunStatus.enabled ? 'active' : ''}`}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 12, minWidth: 0 }}>
            <div className="bento-takeover-icon">
              <Shield size={18} />
            </div>
            <div style={{ minWidth: 0 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 6, fontWeight: 700, fontSize: 14 }}>
                <span>TUN {isZh ? '虚拟网卡' : 'Mode'}</span>
                <Badge tone={tunStatus.privilegeReady ? 'success' : 'warning'}>
                  {tunStatus.privilegeReady ? (isZh ? '已授权' : 'Ready') : (isZh ? '需授权' : 'Needs Caps')}
                </Badge>
              </div>
              <div style={{ fontSize: 12, opacity: 0.8 }}>
                {tunStatus.stack} · {tunStatus.device}
                {!tunStatus.supported ? ` · ${tunStatus.hint}` : ''}
              </div>
            </div>
          </div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            {tunStatus.supported && !tunStatus.privilegeReady && (
              <Button size="sm" variant="tonal" disabled={busyTun} onClick={() => void handleAuthorizeTun()}>
                {isZh ? '授权' : 'Authorize'}
              </Button>
            )}
            <Switch
              checked={tunStatus.enabled}
              disabled={busyTun || !tunStatus.supported}
              onChange={(v) => void handleToggleTun(v)}
            />
          </div>
        </div>

        {/* Active Profile Switcher */}
        <div className="bento-info-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 700, fontSize: 13 }}>
              <FileCode2 size={15} />
              {isZh ? '当前配置' : 'Active Profile'}
            </span>
            <Button size="sm" variant="outline" onClick={() => setActiveTab('profiles')}>
              {isZh ? '管理' : 'Manage'}
            </Button>
          </div>
          {profiles.length > 0 ? (
            <select
              value={activeProfile?.id ?? ''}
              onChange={(e) => void handleSwitchProfile(e.target.value)}
            >
              {profiles.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} ({p.source})
                </option>
              ))}
            </select>
          ) : (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '暂无配置文件，请前往“配置”页导入或添加订阅。' : 'No profiles yet. Add one in Profiles.'}
            </div>
          )}
        </div>

        {/* LAN Access */}
        <div className="bento-info-card bento-span-2">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <span style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 700, fontSize: 13 }}>
              <Wifi size={15} />
              {isZh ? '本地与局域网入口' : 'Endpoints & LAN'}
            </span>
            <Badge>Mixed :{coreStatus.proxyPort}</Badge>
          </div>
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
            <Badge tone="accent">127.0.0.1:{coreStatus.proxyPort}</Badge>
            {lanIps.map((ip) => (
              <Badge key={ip}>
                {ip}:{coreStatus.proxyPort}
              </Badge>
            ))}
          </div>
        </div>

        {/* Privilege Warnings Banner */}
        {warnings.length > 0 && (
          <Card className="bento-span-4">
            <CardHeader
              icon={<AlertTriangle size={17} />}
              title={isZh ? `权限与降级告警 (${warnings.length})` : `Privilege Warnings (${warnings.length})`}
              subtitle={isZh ? '来自 calibox-core GET /warnings' : 'Reported by calibox-core GET /warnings'}
              action={
                tunStatus.supported && (
                  <Button size="sm" variant="tonal" onClick={() => void handleAuthorizeTun()}>
                    {isZh ? '一键授权 Linux 能力' : 'Grant Linux Capabilities'}
                  </Button>
                )
              }
            />
            <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              {warnings.map((w, idx) => (
                <div
                  key={`${w.code}-${idx}`}
                  style={{
                    padding: '8px 12px',
                    borderRadius: 10,
                    background: 'var(--surface-2)',
                    fontSize: 12.5,
                    display: 'flex',
                    justifyContent: 'space-between',
                    gap: 10,
                    flexWrap: 'wrap',
                  }}
                >
                  <div>
                    <strong>{w.feature}</strong> · {w.message}
                  </div>
                  <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                    <Badge tone="warning">{w.action}</Badge>
                    {w.required_caps.map((cap) => (
                      <Badge key={cap}>{cap}</Badge>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          </Card>
        )}

        {/* Connectivity Matrix */}
        <Card className="bento-span-4">
          <CardHeader
            icon={<Activity size={17} />}
            title={isZh ? '连通性测试' : 'Connectivity Matrix'}
            action={
              <Button size="sm" variant="tonal" disabled={probingConn} onClick={() => void handleProbeConnectivity()}>
                <RefreshCw size={12} />
                {probingConn ? (isZh ? '检测中...' : 'Probing...') : (isZh ? '开始检测' : 'Run Check')}
              </Button>
            }
          />
          {connTargets.length === 0 ? (
            <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '点击“开始检测”通过当前代理通道并发探测 Google / GitHub / Cloudflare / Apple。' : 'Run check to probe common targets.'}
            </div>
          ) : (
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 10 }}>
              {connTargets.map((item) => (
                <div
                  key={item.name}
                  style={{
                    padding: '10px 12px',
                    borderRadius: 12,
                    background: 'var(--surface-2)',
                    display: 'flex',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                  }}
                >
                  <div>
                    <div style={{ fontWeight: 600, fontSize: 13 }}>{item.name}</div>
                    <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                      {item.status ? `HTTP ${item.status}` : item.error || 'Error'}
                    </div>
                  </div>
                  <Badge tone={item.ok ? 'success' : 'danger'}>
                    {item.ok && item.latencyMs !== null ? `${item.latencyMs} ms` : 'FAIL'}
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
