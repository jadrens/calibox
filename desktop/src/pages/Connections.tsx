import { useAtomValue } from 'jotai';
import { Pause, Play, X } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { onRowKey } from '~/app/rowKey';
import { useCore, useDocumentVisible } from '~/app/useCore';
import { RuleDialog } from '~/components/RuleDialog';
import { Button, CoreStopped, Empty, KeyValue, Loading, Modal, Page, SearchBox } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { ConnectionsSnapshot } from '~/types/calibox';
import {
  type ConnectionRow,
  connectionMatches,
  createSnapshotThrottler,
  hostOf,
  reconcileConnectionRows,
  reconcileNow,
  reconcileTotals,
  ruleText,
} from '~/utils/connections';
import { formatBytes, formatDuration, formatSpeed } from '~/utils/format';

type SortKey = 'time' | 'speed' | 'traffic';

const ConnectionRowItem = memo(function ConnectionRowItem({
  row: c,
  ageText,
  closeLabel,
  onSelect,
  onClose,
}: {
  row: ConnectionRow;
  ageText: string;
  closeLabel: string;
  onSelect: (row: ConnectionRow) => void;
  onClose: (id: string) => void;
}) {
  const host = hostOf(c);
  return (
    <tr className="clickable" tabIndex={0} onClick={() => onSelect(c)} onKeyDown={onRowKey(() => onSelect(c))}>
      <td title={host}>
        {host}
        <span className="muted">:{c.metadata.destinationPort}</span>
        <small>{[c.metadata.process, (c.metadata.protocol ?? c.metadata.network).toUpperCase()].filter(Boolean).join(' · ')}</small>
      </td>
      <td title={[...c.chains].reverse().join(' → ')}>
        {c.chains[0] ?? 'DIRECT'}
        {c.chains.length > 1 && <small>{c.chains[c.chains.length - 1]}</small>}
      </td>
      <td className="wide-only" title={ruleText(c)}>
        {c.rulePayload || c.rule || '—'}
        {c.rulePayload && <small>{c.rule}</small>}
      </td>
      {/* What is idle steps back, so that the connections in use stand out. */}
      <td className={`right flow ${c.down + c.up > 0 ? '' : 'idle'}`}>
        {c.down + c.up > 0 ? (
          <>
            <i className="down">↓</i> {formatSpeed(c.down)}
            <small>
              <i className="up">↑</i> {formatSpeed(c.up)}
            </small>
          </>
        ) : (
          '—'
        )}
      </td>
      <td className="right flow">
        <i className="down">↓</i> {formatBytes(c.download)}
        <small>
          <i className="up">↑</i> {formatBytes(c.upload)}
        </small>
      </td>
      <td className="right muted">{ageText}</td>
      <td className="right" onClick={(e) => e.stopPropagation()}>
        <Button kind="quiet" small icon={closeLabel} onClick={() => onClose(c.id)}>
          <X size={14} />
        </Button>
      </td>
    </tr>
  );
});

export function ConnectionsPage() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const visible = useDocumentVisible();
  const [rows, setRows] = useState<ConnectionRow[]>([]);
  const [totals, setTotals] = useState({ up: 0, down: 0 });
  const [loaded, setLoaded] = useState(false);
  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<SortKey>('time');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [draft, setDraft] = useState<{ rule: string; note: string } | null>(null);
  const rowsRef = useRef<ConnectionRow[]>([]);
  const selectedIdRef = useRef<string | null>(null);
  const selectedSnapRef = useRef<ConnectionRow | null>(null);
  selectedIdRef.current = selectedId;
  const last = useRef<{ at: number; bytes: Map<string, [number, number]> }>({ at: 0, bytes: new Map() });
  const [now, setNow] = useState(Date.now);

  useEffect(() => {
    if (!running || paused || !visible) return;
    last.current = { at: 0, bytes: new Map() };
    const throttler = createSnapshotThrottler<ConnectionsSnapshot>(
      1000,
      (snap, at) => {
        const { at: before, bytes } = last.current;
        const list = snap.connections ?? [];
        const reconciled = reconcileConnectionRows(rowsRef.current, list, bytes, at, before);
        rowsRef.current = reconciled.rows;
        last.current = { at, bytes: reconciled.bytes };
        setLoaded(true);
        setRows((prev) => (prev === reconciled.rows ? prev : reconciled.rows));
        setTotals((prev) => reconcileTotals(prev, snap.uploadTotal ?? 0, snap.downloadTotal ?? 0));
        setNow((prev) => reconcileNow(prev, at, list.length > 0 || selectedIdRef.current !== null));
      },
      (fn, ms) => window.setTimeout(fn, ms),
      (id) => window.clearTimeout(id),
    );
    const unsub = caliboxApi.subscribeConnections(api, (snap) => {
      throttler.push(snap, Date.now());
    });
    return () => {
      throttler.clear();
      unsub();
    };
  }, [api, running, paused, visible]);

  const selected = useMemo(() => {
    if (!selectedId) return null;
    const live = rows.find((r) => r.id === selectedId);
    if (live) {
      selectedSnapRef.current = live;
      return live;
    }
    return selectedSnapRef.current;
  }, [rows, selectedId]);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    const list = q ? rows.filter((c) => connectionMatches(c, q)) : [...rows];
    const value: Record<SortKey, (c: ConnectionRow) => number> = {
      time: (c) => c.startMs,
      speed: (c) => c.up + c.down,
      traffic: (c) => c.upload + c.download,
    };
    const metric = value[sort];
    return list.sort((a, b) => metric(b) - metric(a)).slice(0, 200);
  }, [rows, search, sort]);

  const clearSelection = useCallback(() => {
    selectedSnapRef.current = null;
    setSelectedId(null);
  }, []);
  const selectRow = useCallback((row: ConnectionRow) => {
    selectedSnapRef.current = row;
    setSelectedId(row.id);
  }, []);
  const close = useCallback(
    (id: string) => {
      setRows((prev) => {
        const next = prev.filter((c) => c.id !== id);
        rowsRef.current = next;
        return next.length === prev.length ? prev : next;
      });
      void attempt(() => caliboxApi.closeConnection(api, id));
    },
    [api],
  );

  const title = t('Connections');
  if (!running) return <CoreStopped title={title} />;

  const makeRule = (c: ConnectionRow) => {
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
  const age = (c: ConnectionRow) => formatDuration(c.startMs > 0 ? Math.max(0, (now - c.startMs) / 1000) : 0, t);
  const closeLabel = t('Close connection');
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
      {!loaded ? (
        <Loading rows={8} />
      ) : shown.length === 0 ? (
        <Empty title={search ? t('No matching connection') : t('No open connections')} />
      ) : (
        <div className="scroll">
          <table className="table num conns">
            <thead>
              <tr>
                <th style={{ width: '30%' }}>{t('Target')}</th>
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
                <ConnectionRowItem
                  key={c.id}
                  row={c}
                  ageText={age(c)}
                  closeLabel={closeLabel}
                  onSelect={selectRow}
                  onClose={close}
                />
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
