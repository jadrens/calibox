import { useAtomValue } from 'jotai';
import { Network, Pause, Play, PlusCircle, Trash2, X } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState, KeyValueRow, Modal } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { ConnectionItem } from '~/types/calibox';
import { formatBytes } from '~/utils/format';

export function ConnectionsPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [connections, setConnections] = useState<ConnectionItem[]>([]);
  const [totals, setTotals] = useState({ up: 0, down: 0 });
  const [selected, setSelected] = useState<ConnectionItem | null>(null);
  const [ruleDraft, setRuleDraft] = useState<{ rule: string; slot: string; note: string } | null>(null);
  const pausedRef = useRef(paused);

  useEffect(() => {
    pausedRef.current = paused;
  }, [paused]);

  useEffect(() => {
    if (!isRunning) {
      setConnections([]);
      return;
    }
    const unsub = caliboxApi.subscribeConnections(apiConfig, (snap) => {
      if (pausedRef.current) return;
      setConnections(snap.connections ?? []);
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

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState icon={<Network size={32} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <div className="toolbar-row">
          <input
            className="m-input"
            data-search-input="true"
            style={{ width: 240 }}
            placeholder={isZh ? '搜索域名、进程、IP、链路...' : 'Search host, process, chain...'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          <Badge tone="accent">{connections.length}</Badge>
          <Badge>↓ {formatBytes(totals.down)}</Badge>
          <Badge>↑ {formatBytes(totals.up)}</Badge>
        </div>
        <div className="toolbar-row">
          <Button size="sm" variant="outline" onClick={() => setPaused((v) => !v)}>
            {paused ? <Play size={13} /> : <Pause size={13} />}
            {paused ? (isZh ? '继续' : 'Resume') : (isZh ? '暂停' : 'Pause')}
          </Button>
          <Button
            size="sm"
            variant="danger"
            onClick={async () => {
              await caliboxApi.closeAllConnections(apiConfig);
              notify(isZh ? '已关闭全部连接' : 'Closed all connections', 'success');
            }}
          >
            <Trash2 size={13} />
            {isZh ? '全部断开' : 'Close All'}
          </Button>
        </div>
      </div>

      <Card>
        {filtered.length === 0 ? (
          <EmptyState title={isZh ? '暂无活动连接' : 'No active connections'} />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{isZh ? '目标' : 'Host'}</th>
                  <th>{isZh ? '进程' : 'Process'}</th>
                  <th>{isZh ? '协议' : 'Proto'}</th>
                  <th>{isZh ? '链路' : 'Chains'}</th>
                  <th>{isZh ? '规则' : 'Rule'}</th>
                  <th>{isZh ? '流量' : 'Traffic'}</th>
                  <th />
                </tr>
              </thead>
              <tbody>
                {filtered.slice(0, 200).map((c) => (
                  <tr key={c.id} style={{ cursor: 'pointer' }} onClick={() => setSelected(c)}>
                    <td className="mono" style={{ maxWidth: 260, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {c.metadata.sniffHost || c.metadata.host || c.metadata.destinationIP}:{c.metadata.destinationPort}
                    </td>
                    <td>{c.metadata.process || '-'}</td>
                    <td><Badge>{c.metadata.network.toUpperCase()}</Badge></td>
                    <td style={{ maxWidth: 220, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {c.chains.slice().reverse().join(' → ')}
                    </td>
                    <td><Badge>{c.rule}</Badge></td>
                    <td className="tabular" style={{ whiteSpace: 'nowrap' }}>
                      ↓{formatBytes(c.download)} / ↑{formatBytes(c.upload)}
                    </td>
                    <td style={{ textAlign: 'right', whiteSpace: 'nowrap' }} onClick={(e) => e.stopPropagation()}>
                      <Button size="sm" variant="outline" title={isZh ? '一键添加路由规则' : 'Add route rule'} onClick={() => openRuleCreator(c)}>
                        <PlusCircle size={12} />
                      </Button>
                      <Button
                        size="sm"
                        variant="danger"
                        style={{ marginLeft: 4 }}
                        onClick={async () => {
                          await caliboxApi.closeConnection(apiConfig, c.id);
                        }}
                      >
                        <X size={12} />
                      </Button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      {selected && (
        <Modal
          title={isZh ? '连接详情' : 'Connection Detail'}
          onClose={() => setSelected(null)}
          footer={
            <>
              <Button variant="tonal" onClick={() => { openRuleCreator(selected); setSelected(null); }}>
                <PlusCircle size={13} />
                {isZh ? '一键创建规则' : 'Create Route Rule'}
              </Button>
              <Button variant="outline" onClick={() => setSelected(null)}>{isZh ? '关闭' : 'Close'}</Button>
            </>
          }
        >
          <KeyValueRow label="Host" value={selected.metadata.host || '-'} />
          <KeyValueRow label="Sniff Host" value={selected.metadata.sniffHost || '-'} />
          <KeyValueRow label="Source" value={`${selected.metadata.sourceIP}:${selected.metadata.sourcePort}`} />
          <KeyValueRow label="Destination" value={`${selected.metadata.destinationIP}:${selected.metadata.destinationPort}`} />
          <KeyValueRow label="Network / Type" value={`${selected.metadata.network} / ${selected.metadata.type}`} />
          <KeyValueRow label="Process" value={selected.metadata.processPath || selected.metadata.process || '-'} />
          <KeyValueRow label="Rule" value={`${selected.rule} ${selected.rulePayload ?? ''}`} />
          <KeyValueRow label="Chains" value={selected.chains.join(' ← ')} />
          <KeyValueRow label="Download / Upload" value={`${formatBytes(selected.download)} / ${formatBytes(selected.upload)}`} />
        </Modal>
      )}

      {ruleDraft && (
        <Modal
          title={isZh ? '从连接创建动态路由规则' : 'Create Dynamic Rule from Connection'}
          onClose={() => setRuleDraft(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setRuleDraft(null)}>{isZh ? '取消' : 'Cancel'}</Button>
              <Button variant="primary" onClick={() => void handleSaveRule()}>{isZh ? '创建' : 'Create'}</Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input className="m-input mono" value={ruleDraft.rule} onChange={(e) => setRuleDraft({ ...ruleDraft, rule: e.target.value })} />
            <input className="m-input" placeholder="Slot" value={ruleDraft.slot} onChange={(e) => setRuleDraft({ ...ruleDraft, slot: e.target.value })} />
            <input className="m-input" placeholder={isZh ? '备注' : 'Note'} value={ruleDraft.note} onChange={(e) => setRuleDraft({ ...ruleDraft, note: e.target.value })} />
          </div>
        </Modal>
      )}
    </div>
  );
}
