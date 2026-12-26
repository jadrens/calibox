import { useAtomValue } from 'jotai';
import { Pause, Play, X } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore } from '~/app/useCore';
import { RuleDialog } from '~/components/RuleDialog';
import { Button, CoreStopped, Empty, KeyValue, Modal, Page, SearchBox } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { ConnectionItem } from '~/types/calibox';
import { formatBytes, formatDuration, formatSpeed } from '~/utils/format';

type Row = ConnectionItem & { up: number; down: number };
type SortKey = 'time' | 'speed' | 'traffic';

const hostOf = ({ metadata: m }: ConnectionItem) => m.sniffHost || m.host || m.destinationIP;

export function ConnectionsPage() {
  const { tr, isZh } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const [rows, setRows] = useState<Row[]>([]);
  const [totals, setTotals] = useState({ up: 0, down: 0 });
  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<SortKey>('time');
  const [selected, setSelected] = useState<Row | null>(null);
  const [draft, setDraft] = useState<{ rule: string; note: string } | null>(null);
  const last = useRef<{ at: number; bytes: Map<string, [number, number]> }>({ at: 0, bytes: new Map() });
  const now = Date.now();

  useEffect(() => {
    if (!running || paused) return;
    last.current = { at: 0, bytes: new Map() };
    return caliboxApi.subscribeConnections(api, (snap) => {
      const at = Date.now();
      const { at: before, bytes } = last.current;
      const seconds = Math.max(0.2, (at - before) / 1000);
      const list = snap.connections ?? [];
      setRows(
        list.map((c) => {
          const old = bytes.get(c.id);
          return {
            ...c,
            up: old ? Math.max(0, (c.upload - old[0]) / seconds) : 0,
            down: old ? Math.max(0, (c.download - old[1]) / seconds) : 0,
          };
        }),
      );
      setTotals({ up: snap.uploadTotal ?? 0, down: snap.downloadTotal ?? 0 });
      last.current = { at, bytes: new Map(list.map((c) => [c.id, [c.upload, c.download]])) };
    });
  }, [api, running, paused]);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    const list = rows.filter(
      (c) =>
        !q ||
        [c.metadata.host, c.metadata.sniffHost, c.metadata.destinationIP, c.metadata.process, c.rule, c.rulePayload, ...c.chains]
          .join('\n')
          .toLowerCase()
          .includes(q),
    );
    const value: Record<SortKey, (c: Row) => number> = {
      time: (c) => Date.parse(c.start) || 0,
      speed: (c) => c.up + c.down,
      traffic: (c) => c.upload + c.download,
    };
    return list.sort((a, b) => value[sort](b) - value[sort](a)).slice(0, 200);
  }, [rows, search, sort]);

  const title = tr('连接', 'Connections');
  if (!running) return <CoreStopped title={title} />;

  const close = (id: string) => {
    setRows((prev) => prev.filter((c) => c.id !== id));
    void attempt(() => caliboxApi.closeConnection(api, id));
  };
  const makeRule = (c: Row) => {
    const { sniffHost, host, destinationIP, process } = c.metadata;
    const domain = sniffHost || host;
    setSelected(null);
    setDraft({
      rule: domain
        ? `DOMAIN-SUFFIX,${domain},DIRECT`
        : `DST-IP-CIDR,${destinationIP}/${destinationIP.includes(':') ? 128 : 32},DIRECT,no-resolve`,
      note: process ?? '',
    });
  };
  const ruleText = (c: Row) => [c.rule, c.rulePayload].filter(Boolean).join(' · ') || '—';
  const age = (c: Row) => formatDuration(Math.max(0, (now - Date.parse(c.start)) / 1000) || 0, isZh);
  const heading = (key: SortKey, label: string) => (
    <button type="button" className={sort === key ? 'on' : ''} title={tr('按这一列排序', 'Sort by this column')} onClick={() => setSort(key)}>
      {label}
      {sort === key && ' ↓'}
    </button>
  );

  return (
    <Page
      fill
      title={title}
      tools={
        <>
          <span className="muted num wide-only">
            {tr(`${rows.length} 个`, `${rows.length} open`)} · ↓ {formatBytes(totals.down)} · ↑ {formatBytes(totals.up)}
          </span>
          <SearchBox value={search} placeholder={tr('域名、程序、节点', 'Host, app or node')} onChange={setSearch} />
          <Button icon={paused ? tr('继续刷新', 'Resume') : tr('暂停刷新', 'Pause')} onClick={() => setPaused((v) => !v)}>
            {paused ? <Play size={14} /> : <Pause size={14} />}
          </Button>
          <Button
            kind="danger"
            disabled={rows.length === 0}
            onClick={() =>
              askConfirm({
                title: tr('断开全部连接？', 'Close all connections?'),
                body: tr(`共 ${rows.length} 个，正在进行的下载会中断。`, `${rows.length} open. Downloads in progress will stop.`),
                action: tr('全部断开', 'Close all'),
                run: () => attempt(() => caliboxApi.closeAllConnections(api)),
              })
            }
          >
            {tr('全部断开', 'Close all')}
          </Button>
        </>
      }
    >
      {shown.length === 0 ? (
        <Empty title={search ? tr('没有符合条件的连接', 'No matching connection') : tr('现在没有连接', 'No open connections')} />
      ) : (
        <div className="scroll">
          <table className="table num">
            <thead>
              <tr>
                <th style={{ width: '32%' }}>{tr('目标', 'Target')}</th>
                <th>{tr('节点', 'Node')}</th>
                <th className="wide-only">{tr('规则', 'Rule')}</th>
                <th className="right" style={{ width: 104 }}>
                  {heading('speed', tr('速度', 'Speed'))}
                </th>
                <th className="right" style={{ width: 96 }}>
                  {heading('traffic', tr('流量', 'Traffic'))}
                </th>
                <th className="right" style={{ width: 92 }}>
                  {heading('time', tr('时长', 'Age'))}
                </th>
                <th style={{ width: 44 }} />
              </tr>
            </thead>
            <tbody>
              {shown.map((c) => (
                <tr key={c.id} className="clickable" onClick={() => setSelected(c)}>
                  <td title={hostOf(c)}>
                    {hostOf(c)}
                    <span className="muted">:{c.metadata.destinationPort}</span>
                    <small>{[c.metadata.process, c.metadata.network.toUpperCase()].filter(Boolean).join(' · ')}</small>
                  </td>
                  <td title={[...c.chains].reverse().join(' → ')}>
                    {c.chains[0] ?? 'DIRECT'}
                    {c.chains.length > 1 && <small>{c.chains[c.chains.length - 1]}</small>}
                  </td>
                  <td className="wide-only" title={ruleText(c)}>
                    {c.rule || '—'}
                    {c.rulePayload && <small>{c.rulePayload}</small>}
                  </td>
                  <td className="right">
                    ↓ {formatSpeed(c.down)}
                    <small>↑ {formatSpeed(c.up)}</small>
                  </td>
                  <td className="right">
                    ↓ {formatBytes(c.download)}
                    <small>↑ {formatBytes(c.upload)}</small>
                  </td>
                  <td className="right muted">{age(c)}</td>
                  <td className="right" onClick={(e) => e.stopPropagation()}>
                    <Button kind="quiet" small icon={tr('断开', 'Close')} onClick={() => close(c.id)}>
                      <X size={14} />
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <AnimatePresence>
        {selected && (
        <Modal
          key="detail"
          title={hostOf(selected)}
          onClose={() => setSelected(null)}
          footer={
            <>
              <Button
                kind="danger"
                onClick={() => {
                  close(selected.id);
                  setSelected(null);
                }}
              >
                {tr('断开', 'Close connection')}
              </Button>
              <Button onClick={() => makeRule(selected)}>{tr('为它添加规则', 'Add a rule for it')}</Button>
            </>
          }
        >
          <KeyValue label={tr('程序', 'App')}>{selected.metadata.processPath || selected.metadata.process || '—'}</KeyValue>
          <KeyValue label={tr('来源', 'Source')}>
            {selected.metadata.sourceIP}:{selected.metadata.sourcePort}
          </KeyValue>
          <KeyValue label={tr('目标地址', 'Destination')}>
            {selected.metadata.destinationIP || selected.metadata.host}:{selected.metadata.destinationPort}
          </KeyValue>
          <KeyValue label={tr('请求的域名', 'Requested host')}>{selected.metadata.host || '—'}</KeyValue>
          <KeyValue label={tr('嗅探到的域名', 'Sniffed host')}>{selected.metadata.sniffHost || '—'}</KeyValue>
          <KeyValue label={tr('入口', 'Inbound')}>
            {selected.metadata.network.toUpperCase()} · {selected.metadata.type}
          </KeyValue>
          <KeyValue label={tr('命中规则', 'Rule')}>{ruleText(selected)}</KeyValue>
          <KeyValue label={tr('经过', 'Route')}>{[...selected.chains].reverse().join(' → ')}</KeyValue>
          <KeyValue label={tr('流量', 'Traffic')}>
            ↓ {formatBytes(selected.download)} · ↑ {formatBytes(selected.upload)}
          </KeyValue>
          <KeyValue label={tr('时长', 'Age')}>{age(selected)}</KeyValue>
        </Modal>
        )}
        {draft && <RuleDialog key="rule" {...draft} onClose={() => setDraft(null)} />}
      </AnimatePresence>
    </Page>
  );
}
