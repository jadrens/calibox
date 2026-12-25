import { useAtomValue } from 'jotai';
import { Network, Pause, Play, PlusCircle, Trash2, X } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState, KeyValueRow, Modal } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { ConnectionItem } from '~/types/calibox';
import { formatBytes, formatDuration, formatSpeed } from '~/utils/format';

interface SpeedEntry {
  downBps: number;
  upBps: number;
}

export function ConnectionsPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [connections, setConnections] = useState<ConnectionItem[]>([]);
  const [speeds, setSpeeds] = useState<Record<string, SpeedEntry>>({});
  const [totals, setTotals] = useState({ up: 0, down: 0 });
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [selected, setSelected] = useState<ConnectionItem | null>(null);
  const [confirmCloseAllOpen, setConfirmCloseAllOpen] = useState(false);
  const [ruleDraft, setRuleDraft] = useState<{ rule: string; slot: string; note: string } | null>(null);

  const pausedRef = useRef(paused);
  const prevSnapRef = useRef<{ ts: number; bytes: Map<string, { down: number; up: number }> } | null>(
    null,
  );

  useEffect(() => {
    pausedRef.current = paused;
  }, [paused]);

  useEffect(() => {
    if (!isRunning) {
      setConnections([]);
      setSpeeds({});
      prevSnapRef.current = null;
      return;
    }
    const unsub = caliboxApi.subscribeConnections(apiConfig, (snap) => {
      if (pausedRef.current) return;
      const now = Date.now();
      const list = snap.connections ?? [];
      const prev = prevSnapRef.current;
      const dtSec = prev ? Math.max(0.2, (now - prev.ts) / 1000) : 1;
      const nextMap = new Map<string, { down: number; up: number }>();
      const nextSpeeds: Record<string, SpeedEntry> = {};

      for (const item of list) {
        nextMap.set(item.id, { down: item.download, up: item.upload });
        const old = prev?.bytes.get(item.id);
        if (old && now - (prev?.ts ?? 0) >= 150) {
          nextSpeeds[item.id] = {
            downBps: Math.max(0, (item.download - old.down) / dtSec),
            upBps: Math.max(0, (item.upload - old.up) / dtSec),
          };
        } else {
          nextSpeeds[item.id] = { downBps: 0, upBps: 0 };
        }
      }

      prevSnapRef.current = { ts: now, bytes: nextMap };
      setConnections(list);
      setSpeeds(nextSpeeds);
      setNowMs(now);
      setTotals({ up: snap.uploadTotal ?? 0, down: snap.downloadTotal ?? 0 });
    });
    return () => unsub();
  }, [apiConfig, isRunning]);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return connections;
    return connections.filter((c) => {
      const m = c.metadata;
      return (
        m.host?.toLowerCase().includes(q) ||
        m.sniffHost?.toLowerCase().includes(q) ||
        m.destinationIP?.toLowerCase().includes(q) ||
        m.process?.toLowerCase().includes(q) ||
        c.rule?.toLowerCase().includes(q) ||
        c.rulePayload?.toLowerCase().includes(q) ||
        c.chains.join(' ').toLowerCase().includes(q)
      );
    });
  }, [connections, search]);

  const openRuleCreator = (conn: ConnectionItem) => {
    const target = conn.metadata.sniffHost || conn.metadata.host || conn.metadata.destinationIP;
    const isIp = !conn.metadata.sniffHost && !conn.metadata.host;
    const rule = isIp
      ? `DST-IP-CIDR,${target}/32,DIRECT,no-resolve`
      : `DOMAIN-SUFFIX,${target},DIRECT`;
    setRuleDraft({ rule, slot: 'default', note: conn.metadata.process || '' });
  };

  const handleSaveRule = async () => {
    if (!ruleDraft) return;
    try {
      await caliboxApi.createRouteRule(apiConfig, {
        rule: ruleDraft.rule.trim(),
        slot: ruleDraft.slot.trim() || 'default',
        note: ruleDraft.note.trim() || undefined,
        enabled: true,
      });
      setRuleDraft(null);
      notify(isZh ? '已创建动态路由规则' : 'Dynamic route rule created', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleConfirmCloseAll = async () => {
    try {
      await caliboxApi.closeAllConnections(apiConfig);
      setConfirmCloseAllOpen(false);
      notify(isZh ? '已断开全部活动连接' : 'Closed all active connections', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState
            icon={<Network size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后可实时查看活动连接与路由详情。' : 'Start the core in Overview to monitor live connections.'}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <div className="toolbar-row" style={{ flex: '1 1 280px' }}>
          <input
            className="m-input"
            data-search-input="true"
            style={{ width: 230, maxWidth: '100%' }}
            placeholder={isZh ? '搜索域名、进程、节点或规则…' : 'Search host, process, outbound...'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          <Badge className="tabular">
            {isZh ? `${connections.length} 个连接` : `${connections.length} active`}
          </Badge>
          <Badge className="tabular">↓ {formatBytes(totals.down)}</Badge>
          <Badge className="tabular">↑ {formatBytes(totals.up)}</Badge>
        </div>
        <div className="toolbar-row">
          <Button size="sm" variant="outline" onClick={() => setPaused((v) => !v)}>
            {paused ? <Play size={13} /> : <Pause size={13} />}
            {paused ? (isZh ? '继续刷新' : 'Resume') : (isZh ? '暂停刷新' : 'Pause')}
          </Button>
          <Button
            size="sm"
            variant="danger"
            disabled={connections.length === 0}
            onClick={() => setConfirmCloseAllOpen(true)}
          >
            <Trash2 size={13} />
            {isZh ? '全部断开' : 'Close All'}
          </Button>
        </div>
      </div>

      <Card style={{ padding: '10px 14px' }}>
        {filtered.length === 0 ? (
          <EmptyState title={isZh ? '暂无活动连接' : 'No active connections'} />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{isZh ? '目标' : 'Target'}</th>
                  <th className="conn-col-outbound">{isZh ? '出口' : 'Outbound'}</th>
                  <th className="conn-col-rule">{isZh ? '规则' : 'Rule'}</th>
                  <th className="num conn-col-speed">{isZh ? '速度' : 'Speed'}</th>
                  <th className="num conn-col-traffic">{isZh ? '流量' : 'Traffic'}</th>
                  <th className="num conn-col-duration">{isZh ? '时长' : 'Time'}</th>
                  <th className="conn-col-close">{isZh ? '关闭' : 'Close'}</th>
                </tr>
              </thead>
              <tbody>
                {filtered.slice(0, 200).map((c) => {
                  const hostLabel = `${
                    c.metadata.sniffHost || c.metadata.host || c.metadata.destinationIP
                  }:${c.metadata.destinationPort}`;
                  const exitNode = c.chains[0] || 'DIRECT';
                  const viaGroup = c.chains.length > 1 ? c.chains[c.chains.length - 1] : null;
                  const ruleText = c.rulePayload
                    ? `${c.rule} · ${c.rulePayload}`
                    : c.rule || (isZh ? '全局' : 'Global');
                  const sp = speeds[c.id] ?? { downBps: 0, upBps: 0 };
                  const startedMs = Date.parse(c.start);
                  const ageSecs = Number.isFinite(startedMs)
                    ? Math.max(0, (nowMs - startedMs) / 1000)
                    : 0;

                  return (
                    <tr
                      key={c.id}
                      style={{ cursor: 'pointer' }}
                      onClick={() => setSelected(c)}
                    >
                      <td title={hostLabel}>
                        <div
                          className="mono"
                          style={{
                            fontWeight: 500,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {hostLabel}
                        </div>
                        <div
                          style={{
                            fontSize: 11,
                            color: 'var(--text-muted)',
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                            marginTop: 1,
                          }}
                        >
                          {c.metadata.network.toUpperCase()}
                          {c.metadata.process ? ` · ${c.metadata.process}` : ''}
                        </div>
                      </td>

                      <td title={c.chains.slice().reverse().join(' → ')}>
                        <div
                          style={{
                            fontWeight: 500,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {exitNode}
                        </div>
                        {viaGroup && viaGroup !== exitNode && (
                          <div
                            style={{
                              fontSize: 11,
                              color: 'var(--text-muted)',
                              overflow: 'hidden',
                              textOverflow: 'ellipsis',
                              whiteSpace: 'nowrap',
                            }}
                          >
                            {viaGroup}
                          </div>
                        )}
                      </td>

                      <td className="conn-col-rule" title={ruleText}>
                        <div
                          style={{
                            fontSize: 12,
                            color: 'var(--text-muted)',
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {ruleText}
                        </div>
                      </td>

                      <td className="num">
                        <div>↓ {formatSpeed(sp.downBps)}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                          ↑ {formatSpeed(sp.upBps)}
                        </div>
                      </td>

                      <td className="num conn-col-traffic">
                        <div>↓ {formatBytes(c.download)}</div>
                        <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                          ↑ {formatBytes(c.upload)}
                        </div>
                      </td>

                      <td className="num conn-col-duration" style={{ color: 'var(--text-muted)' }}>
                        {formatDuration(ageSecs, isZh)}
                      </td>

                      <td
                        style={{ textAlign: 'right', overflow: 'visible' }}
                        onClick={(e) => e.stopPropagation()}
                      >
                        <Button
                          size="icon"
                          variant="ghost"
                          title={isZh ? '断开此连接' : 'Close connection'}
                          aria-label={isZh ? `断开与 ${hostLabel} 的连接` : `Close connection to ${hostLabel}`}
                          onClick={async () => {
                            await caliboxApi.closeConnection(apiConfig, c.id);
                          }}
                        >
                          <X size={14} />
                        </Button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      {confirmCloseAllOpen && (
        <Modal
          title={isZh ? '确认断开全部连接' : 'Close All Connections'}
          onClose={() => setConfirmCloseAllOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmCloseAllOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="danger" onClick={() => void handleConfirmCloseAll()}>
                <Trash2 size={13} />
                {isZh ? '确认全部断开' : 'Close All'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? `即将断开当前全部 ${connections.length} 个活动连接，正在进行的下载或长连接会话可能会中断。是否继续？`
              : `This will immediately terminate all ${connections.length} active connections. Ongoing downloads or streams may be interrupted.`}
          </p>
        </Modal>
      )}

      {selected && (
        <Modal
          title={isZh ? '连接详情' : 'Connection Details'}
          onClose={() => setSelected(null)}
          footer={
            <>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.closeConnection(apiConfig, selected.id);
                  setSelected(null);
                }}
              >
                <X size={13} />
                {isZh ? '断开此连接' : 'Close Connection'}
              </Button>
              <Button
                variant="outline"
                onClick={() => {
                  openRuleCreator(selected);
                  setSelected(null);
                }}
              >
                <PlusCircle size={13} />
                {isZh ? '为此目标添加规则' : 'Create Route Rule'}
              </Button>
              <Button variant="primary" onClick={() => setSelected(null)}>
                {isZh ? '完成' : 'Done'}
              </Button>
            </>
          }
        >
          <KeyValueRow
            label={isZh ? '目标主机' : 'Host'}
            value={selected.metadata.host || '—'}
          />
          <KeyValueRow
            label={isZh ? '嗅探域名' : 'Sniffed Host'}
            value={selected.metadata.sniffHost || '—'}
          />
          <KeyValueRow
            label={isZh ? '来源地址' : 'Source'}
            value={`${selected.metadata.sourceIP}:${selected.metadata.sourcePort}`}
          />
          <KeyValueRow
            label={isZh ? '目标地址' : 'Destination'}
            value={`${selected.metadata.destinationIP || selected.metadata.host}:${selected.metadata.destinationPort}`}
          />
          <KeyValueRow
            label={isZh ? '协议与入站' : 'Protocol / Inbound'}
            value={`${selected.metadata.network.toUpperCase()} / ${selected.metadata.type}`}
          />
          <KeyValueRow
            label={isZh ? '所属进程' : 'Process'}
            value={selected.metadata.processPath || selected.metadata.process || '—'}
          />
          <KeyValueRow
            label={isZh ? '命中规则' : 'Matched Rule'}
            value={
              selected.rulePayload
                ? `${selected.rule} (${selected.rulePayload})`
                : selected.rule || '—'
            }
          />
          <KeyValueRow
            label={isZh ? '代理链路' : 'Outbound Chain'}
            value={selected.chains.slice().reverse().join(' → ')}
          />
          <KeyValueRow
            label={isZh ? '下行 / 上行流量' : 'Download / Upload'}
            value={`${formatBytes(selected.download)} / ${formatBytes(selected.upload)}`}
          />
          <KeyValueRow
            label={isZh ? '持续时长' : 'Duration'}
            value={formatDuration(
              Math.max(0, (nowMs - Date.parse(selected.start)) / 1000),
              isZh,
            )}
          />
        </Modal>
      )}

      {ruleDraft && (
        <Modal
          title={isZh ? '为连接目标创建动态规则' : 'Create Dynamic Rule from Connection'}
          onClose={() => setRuleDraft(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setRuleDraft(null)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="primary" onClick={() => void handleSaveRule()}>
                {isZh ? '确认创建' : 'Create'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              className="m-input mono"
              value={ruleDraft.rule}
              onChange={(e) => setRuleDraft({ ...ruleDraft, rule: e.target.value })}
            />
            <input
              className="m-input"
              placeholder={isZh ? '插入位置（默认 default）' : 'Slot (default)'}
              value={ruleDraft.slot}
              onChange={(e) => setRuleDraft({ ...ruleDraft, slot: e.target.value })}
            />
            <input
              className="m-input"
              placeholder={isZh ? '备注说明' : 'Note'}
              value={ruleDraft.note}
              onChange={(e) => setRuleDraft({ ...ruleDraft, note: e.target.value })}
            />
          </div>
        </Modal>
      )}
    </div>
  );
}
