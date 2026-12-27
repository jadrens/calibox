import { useAtomValue } from 'jotai';
import { Pause, Play, X } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore, useDocumentVisible } from '~/app/useCore';
import { RuleDialog } from '~/components/RuleDialog';
import { Button, CoreStopped, Empty, KeyValue, Modal, Page, SearchBox } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { ConnectionItem } from '~/types/calibox';
import { formatBytes, formatDuration, formatSpeed } from '~/utils/format';

type Row = ConnectionItem & { up: number; down: number; startMs: number };
type SortKey = 'time' | 'speed' | 'traffic';

const hostOf = ({ metadata: m }: ConnectionItem) => m.sniffHost || m.host || m.destinationIP;

function connectionMatches(c: Row, q: string): boolean {
  const m = c.metadata;
  if (
    m.host?.toLowerCase().includes(q) ||
    m.sniffHost?.toLowerCase().includes(q) ||
    m.destinationIP?.toLowerCase().includes(q) ||
    m.process?.toLowerCase().includes(q) ||
    m.protocol?.toLowerCase().includes(q) ||
    m.asName?.toLowerCase().includes(q) ||
    c.rule?.toLowerCase().includes(q) ||
    c.rulePayload?.toLowerCase().includes(q)
  ) {
    return true;
  }
  for (let i = 0; i < c.chains.length; i++) {
    if (c.chains[i].toLowerCase().includes(q)) return true;
  }
  return false;
}

export function ConnectionsPage() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const visible = useDocumentVisible();
  const [rows, setRows] = useState<Row[]>([]);
  const [totals, setTotals] = useState({ up: 0, down: 0 });
  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<SortKey>('time');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedSnap, setSelectedSnap] = useState<Row | null>(null);
  const [draft, setDraft] = useState<{ rule: string; note: string } | null>(null);
  const last = useRef<{ at: number; bytes: Map<string, [number, number]> }>({ at: 0, bytes: new Map() });
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!running || !visible) return;
    setNow(Date.now());
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [running, visible]);

  useEffect(() => {
    if (!running || paused || !visible) return;
    last.current = { at: 0, bytes: new Map() };
    return caliboxApi.subscribeConnections(api, (snap) => {
      const at = Date.now();
      const { at: before, bytes } = last.current;
      const seconds = Math.max(0.2, (at - before) / 1000);
      const list = snap.connections ?? [];
      const nextBytes = new Map<string, [number, number]>();
      const nextRows: Row[] = [];
      for (let i = 0; i < list.length; i++) {
        const c = list[i];
        const old = bytes.get(c.id);
        nextBytes.set(c.id, [c.upload, c.download]);
        nextRows.push({
          ...c,
          up: old ? Math.max(0, (c.upload - old[0]) / seconds) : 0,
          down: old ? Math.max(0, (c.download - old[1]) / seconds) : 0,
          startMs: Date.parse(c.start) || 0,
        });
      }
      setRows(nextRows);
      setTotals({ up: snap.uploadTotal ?? 0, down: snap.downloadTotal ?? 0 });
      last.current = { at, bytes: nextBytes };
    });
  }, [api, running, paused, visible]);

  const selected = useMemo(() => {
    if (!selectedId) return null;
    return rows.find((r) => r.id === selectedId) ?? selectedSnap;
  }, [rows, selectedId, selectedSnap]);
  useEffect(() => {
    if (selected) setSelectedSnap(selected);
  }, [selected]);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    const list = q ? rows.filter((c) => connectionMatches(c, q)) : [...rows];
    const value: Record<SortKey, (c: Row) => number> = {
      time: (c) => c.startMs,
      speed: (c) => c.up + c.down,
      traffic: (c) => c.upload + c.download,
    };
    const metric = value[sort];
    return list.sort((a, b) => metric(b) - metric(a)).slice(0, 200);
  }, [rows, search, sort]);

  const title = t('Connections');
  if (!running) return <CoreStopped title={title} />;

  const clearSelection = () => {
    setSelectedId(null);
    setSelectedSnap(null);
  };
  const close = (id: string) => {
    setRows((prev) => prev.filter((c) => c.id !== id));
    void attempt(() => caliboxApi.closeConnection(api, id));
  };
  const makeRule = (c: Row) => {
    const { sniffHost, host, destinationIP, process } = c.metadata;
    const domain = sniffHost || host;
    clearSelection();
    setDraft({
      rule: domain
        ? `DOMAIN-SUFFIX,${domain},DIRECT`
        : `DST-IP-CIDR,${destinationIP}/${destinationIP.includes(':') ? 128 : 32},DIRECT,no-resolve`,
      note: process ?? '',
    });
  };
  const ruleText = (c: Row) => [c.rule, c.rulePayload].filter(Boolean).join(' · ') || '—';
  const age = (c: Row) => formatDuration(c.startMs > 0 ? Math.max(0, (now - c.startMs) / 1000) : 0, t);
  const heading = (key: SortKey, label: string) => (
    <button type="button" className={sort === key ? 'on' : ''} title={t('Sort by this column')} onClick={() => setSort(key)}>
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
            {t('{0} open', rows.length)} · ↓ {formatBytes(totals.down)} · ↑ {formatBytes(totals.up)}
          </span>
          <SearchBox value={search} placeholder={t('Host, app or node')} onChange={setSearch} />
          <Button icon={paused ? t('Resume') : t('Pause')} onClick={() => setPaused((v) => !v)}>
            {paused ? <Play size={14} /> : <Pause size={14} />}
          </Button>
          <Button
            kind="danger"
            disabled={rows.length === 0}
            onClick={() =>
              askConfirm({
                title: t('Close all connections?'),
                body: t('{0} open. Downloads in progress will stop.', rows.length),
                action: t('Close all'),
                run: () => attempt(() => caliboxApi.closeAllConnections(api)),
              })
            }
          >
            {t('Close all')}
          </Button>
        </>
      }
    >
      {shown.length === 0 ? (
        <Empty title={search ? t('No matching connection') : t('No open connections')} />
      ) : (
        <div className="scroll">
          <table className="table num">
            <thead>
              <tr>
                <th style={{ width: '32%' }}>{t('Target')}</th>
                <th>{t('Node')}</th>
                <th className="wide-only">{t('Rule')}</th>
                <th className="right" style={{ width: 104 }}>
                  {heading('speed', t('Speed'))}
                </th>
                <th className="right" style={{ width: 96 }}>
                  {heading('traffic', t('Traffic'))}
                </th>
                <th className="right" style={{ width: 92 }}>
                  {heading('time', t('Age'))}
                </th>
                <th style={{ width: 44 }} />
              </tr>
            </thead>
            <tbody>
              {shown.map((c) => (
                <tr
                  key={c.id}
                  className="clickable"
                  onClick={() => {
                    setSelectedId(c.id);
                    setSelectedSnap(c);
                  }}
                >
                  <td title={hostOf(c)}>
                    {hostOf(c)}
                    <span className="muted">:{c.metadata.destinationPort}</span>
                    <small>{[c.metadata.process, (c.metadata.protocol ?? c.metadata.network).toUpperCase()].filter(Boolean).join(' · ')}</small>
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
                    <Button kind="quiet" small icon={t('Close connection')} onClick={() => close(c.id)}>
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
          onClose={clearSelection}
          footer={
            <>
              <Button
                kind="danger"
                onClick={() => {
                  close(selected.id);
                  clearSelection();
                }}
              >
                {t('Close connection')}
              </Button>
              <Button onClick={() => makeRule(selected)}>{t('Add a rule for it')}</Button>
            </>
          }
        >
          <KeyValue label={t('App')}>{selected.metadata.processPath || selected.metadata.process || '—'}</KeyValue>
          {typeof selected.metadata.uid === 'number' && (
            <KeyValue label="UID">
              {selected.metadata.uid}
              {typeof selected.metadata.gid === 'number' && ` · GID ${selected.metadata.gid}`}
              {Boolean(selected.metadata.mark) && ` · fwmark ${selected.metadata.mark}`}
            </KeyValue>
          )}
          {selected.metadata.user && <KeyValue label={t('User')}>{selected.metadata.user}</KeyValue>}
          <KeyValue label={t('Source')}>
            {selected.metadata.sourceIP}:{selected.metadata.sourcePort}
          </KeyValue>
          <KeyValue label={t('Destination')}>
            {selected.metadata.destinationIP || selected.metadata.host}:{selected.metadata.destinationPort}
          </KeyValue>
          {typeof selected.metadata.asn === 'number' && (
            <KeyValue label="ASN">
              AS{selected.metadata.asn} {selected.metadata.asName}
            </KeyValue>
          )}
          {selected.metadata.protocol && <KeyValue label={t('Protocol')}>{selected.metadata.protocol.toUpperCase()}</KeyValue>}
          <KeyValue label={t('Requested host')}>{selected.metadata.host || '—'}</KeyValue>
          <KeyValue label={t('Sniffed host')}>{selected.metadata.sniffHost || '—'}</KeyValue>
          <KeyValue label={t('Inbound')}>
            {selected.metadata.network.toUpperCase()} · {selected.metadata.type}
          </KeyValue>
          <KeyValue label={t('Rule')}>{ruleText(selected)}</KeyValue>
          <KeyValue label={t('Route')}>{[...selected.chains].reverse().join(' → ')}</KeyValue>
          <KeyValue label={t('Traffic')}>
            ↓ {formatBytes(selected.download)} · ↑ {formatBytes(selected.upload)}
          </KeyValue>
          <KeyValue label={t('Age')}>{age(selected)}</KeyValue>
        </Modal>
        )}
        {draft && <RuleDialog key="rule" {...draft} onClose={() => setDraft(null)} />}
      </AnimatePresence>
    </Page>
  );
}
