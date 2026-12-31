import { useAtomValue } from 'jotai';
import { ChevronDown, ChevronRight, Trash2 } from 'lucide-react';
import { Fragment, memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { onRowKey } from '~/app/rowKey';
import { useDocumentVisible, useRefresh } from '~/app/useCore';
import { useSettings } from '~/app/useSettings';
import { Button, Chip, Empty, KeyValue, SearchBox, Segmented, Select, Tabs } from '~/components/ui';
import { type Translate, useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { CapturedExchange, CapturedFrame, CaptureStatus, CaptureSummary } from '~/types/calibox';
import {
  appendFrames,
  asText,
  byConnection,
  type CaptureFilter,
  decodeBase64,
  hexDump,
  isHttp,
  isOpen,
  matches,
  merge,
  NO_FILTER,
  pathOf,
  processOf,
} from '~/utils/capture';
import { formatBytes } from '~/utils/format';

const PAGE = 300;
const FRAMES = 100;
const MAX_LIVE_FRAMES = 500;
/** Longer payloads are cut until all of them is asked for. */
const SHOWN = 4096;
const LIMITS = [0, 256 << 10, 1 << 20, 4 << 20, 16 << 20, 64 << 20, 256 << 20];

const NAMES: Record<string, string> = { ws: 'WebSocket', wss: 'WebSocket', tls: 'TLS', quic: 'QUIC' };
const nameOf = (protocol: string) => NAMES[protocol] ?? protocol.toUpperCase();
const portOf = (r: CaptureSummary) => (r.connection && r.connection.network !== 'icmp' ? r.connection.destination.replace(/^.*:/, ':') : '');

function duration(ms: number): string {
  if (ms < 1000) return `${ms} ms`;
  const s = ms / 1000;
  return s < 60 ? `${s.toFixed(1)} s` : `${Math.floor(s / 60)}:${String(Math.floor(s % 60)).padStart(2, '0')}`;
}

function endOf(r: CaptureSummary, t: Translate): string {
  const c = r.connection;
  if (!c || c.ended_ms === null) return c ? t('Open') : '—';
  const by = c.closed_by === 'client' ? t('by the app') : c.closed_by === 'server' ? t('by the server') : '';
  if (c.close === 'fin') return `FIN ${by}`.trim();
  if (c.close === 'rst') return `RST ${by}`.trim();
  return c.close === 'timeout' ? t('Timed out') : t('Closed');
}

const shortEnd = (r: CaptureSummary, t: Translate) => {
  const close = r.connection?.close;
  return close === 'fin' || close === 'rst' ? close.toUpperCase() : endOf(r, t);
};

function formatHttpMessage(
  headers: [string, string][],
  body: string | null,
  encoding: string,
  cut: boolean,
  t: Translate,
): string {
  const data = encoding === 'base64' && body ? decodeBase64(body, SHOWN) : null;
  return [
    headers.map(([k, v]) => `${k}: ${v}`).join('\n'),
    data ? hexDump(data) : body,
    cut && t('(truncated)'),
  ]
    .filter(Boolean)
    .join('\n\n');
}

const Frame = memo(function Frame({ frame, hex }: { frame: CapturedFrame; hex: boolean }) {
  const { t } = useI18n();
  const [all, setAll] = useState(false);
  const data = useMemo(() => decodeBase64(frame.payload_base64), [frame.payload_base64]);
  const part = useMemo(() => (all ? data : data.subarray(0, SHOWN)), [all, data]);
  const preview = useMemo(() => {
    if (data.length === 0) return null;
    const text = hex ? null : asText(part);
    return { isHex: text === null, content: text ?? hexDump(part) };
  }, [data.length, hex, part]);
  const time = new Date(frame.timestamp_ms);
  return (
    <div className={`frame ${frame.direction}`}>
      <small className="muted num">
        <span>#{frame.seq}</span>
        <b>{frame.direction === 'c2s' ? `↑ ${t('sent')}` : `↓ ${t('received')}`}</b>
        <span className="grow clip" title={frame.summary}>
          {frame.opcode ?? frame.summary.replace(/ \(\d+ B\)$/, '').replace(/ (c2s|s2c)$/, '')}
        </span>
        <span>{formatBytes(frame.length)}</span>
        <span>
          {time.toLocaleTimeString()}.{String(time.getMilliseconds()).padStart(3, '0')}
        </span>
      </small>
      {preview && <div className={`code ${preview.isHex ? 'hex' : ''}`}>{preview.content}</div>}
      <div className="row">
        {data.length > part.length && (
          <Button small kind="quiet" onClick={() => setAll(true)}>
            {t('Show all {0}', formatBytes(data.length))}
          </Button>
        )}
        {data.length < frame.length && <small className="muted">{t('Only {0} of {1} saved', formatBytes(data.length), formatBytes(frame.length))}</small>}
      </div>
    </div>
  );
});

function Detail({ row, frames, onFrames }: { row: CaptureSummary; frames: CapturedFrame[]; onFrames: (id: number, more: CapturedFrame[]) => void }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const http = isHttp(row);
  const { id } = row;
  const [tab, setTab] = useState<'overview' | 'request' | 'response' | 'diff' | 'data'>(http ? 'overview' : 'data');
  const [item, setItem] = useState<CapturedExchange | null>(null);
  const [total, setTotal] = useState(0);
  const [hex, setHex] = useState(false);

  const more = useCallback(
    async (offset: number) => {
      const page = await caliboxApi.getCaptureFrames(api, id, offset, FRAMES);
      setTotal(page.total);
      onFrames(id, page.frames);
    },
    [api, id, onFrames],
  );
  useEffect(() => {
    let current = true;
    void attempt(() => caliboxApi.getCaptureDetail(api, id)).then((d) => current && d && setItem(d));
    void more(0).catch(() => {});
    return () => {
      current = false;
    };
  }, [api, id, more]);

  const requestMessage = useMemo(
    () =>
      tab === 'request' && item
        ? formatHttpMessage(item.request_headers, item.request_body, item.request_body_encoding, item.request_body_truncated, t)
        : '',
    [item, t, tab],
  );
  const responseMessage = useMemo(
    () =>
      tab === 'response' && item
        ? formatHttpMessage(item.response_headers, item.response_body, item.response_body_encoding, item.response_body_truncated, t)
        : '',
    [item, t, tab],
  );
  const diffMessage = useMemo(
    () => (tab === 'diff' && item ? JSON.stringify(item.rewrite_diff, null, 2) : ''),
    [item, tab],
  );
  const c = row.connection;
  const m = row.metadata ?? {};
  const list = (value: string[] | string | null | undefined) => (Array.isArray(value) ? value.join(', ') : value);
  const facts: Array<[string, string | number | null | undefined | false]> = [
    [t('Address'), http ? row.url : row.host],
    [t('Request'), http && `${row.method} · ${row.status || '—'}`],
    [t('Protocol'), `${nameOf(row.protocol)}${row.mitm ? ` · ${t('decrypted')}` : ''}${row.rewritten ? ` · ${t('rewritten')}` : ''}`],
    ['SNI', m.sni],
    ['ALPN', list(m.alpn)],
    [t('Version'), m.tls_version ?? (m.quic_version && `QUIC v${m.quic_version}`)],
    [t('Query'), m.query && `${m.query_type ?? ''} ${m.query}`.trim()],
    [t('SSH client'), m.client_banner],
    [t('SSH server'), m.server_banner],
    [t('App'), m.process_path || m.process],
    ['UID', m.uid],
    [t('User'), m.user],
    [t('Source'), c && `${c.network.toUpperCase()} ${c.source}`],
    [t('Destination'), c?.destination],
    [t('Destination IP'), m.destination_ip && `${m.destination_ip}${m.asn ? ` · AS${m.asn} ${m.as_name ?? ''}` : ''}`],
    [t('Inbound'), m.inbound],
    [t('Rule'), m.rule],
    [t('Route'), m.chains && [...m.chains].reverse().join(' → ')],
    [t('Started'), new Date(c?.started_ms ?? row.timestamp).toLocaleString()],
    [t('Duration'), duration(row.duration_ms)],
    [t('Connection'), endOf(row, t)],
    [t('Size'), `↓ ${formatBytes(row.response_size)} · ↑ ${formatBytes(row.request_size)}`],
    [t('Saved'), `${formatBytes(row.captured_size)}${row.limited ? ` · ${t('limit reached')}` : ''}`],
    [t('Error'), row.error],
  ];

  return (
    <div className="capture-detail">
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'overview', label: t('Summary') },
          ...(http ? [{ value: 'request' as const, label: t('Request') }, { value: 'response' as const, label: t('Response') }] : []),
          ...(item?.rewrite_diff ? [{ value: 'diff' as const, label: t('Rewrite') }] : []),
          ...(!http || row.frame_count > 0 ? [{ value: 'data' as const, label: t('Data {0}', row.frame_count) }] : []),
        ]}
      />
      {tab === 'overview' &&
        facts.map(
          ([label, value]) =>
            value !== null &&
            value !== undefined &&
            value !== false &&
            value !== '' && (
              <KeyValue key={label} label={label}>
                {value}
              </KeyValue>
            ),
        )}
      {tab === 'request' && item && (
        <div className="code">{requestMessage}</div>
      )}
      {tab === 'response' && item && (
        <div className="code">{responseMessage}</div>
      )}
      {tab === 'diff' && item && <div className="code">{diffMessage}</div>}
      {tab === 'data' && (
        <>
          <div className="row" style={{ paddingBottom: 10 }}>
            <Segmented
              value={hex ? 'hex' : 'auto'}
              label={t('Show data as')}
              onChange={(v) => setHex(v === 'hex')}
              options={[
                { value: 'auto', label: t('Text') },
                { value: 'hex', label: t('Bytes') },
              ]}
            />
            {(row.protocol === 'tls' || row.protocol === 'quic' || row.protocol === 'ssh') && <span className="muted">{t('This data is encrypted.')}</span>}
          </div>
          {frames.length === 0 && <p className="muted">{row.limited ? t('No data was saved because of the limit.') : t('No data yet.')}</p>}
          {frames.map((f) => (
            <Frame key={f.seq} frame={f} hex={hex} />
          ))}
          {frames.length < total && (
            <Button onClick={() => void attempt(() => more(frames.length))}>{t('Load more')}</Button>
          )}
        </>
      )}
    </div>
  );
}

function Cells({ row, child, count, open }: { row: CaptureSummary; child?: boolean; count?: number; open?: boolean }) {
  const { t } = useI18n();
  const http = isHttp(row);
  const process = processOf(row);
  return (
    <>
      <td title={http ? row.url : row.connection?.destination}>
        {count ? (
          <>
            {open ? <ChevronDown size={14} /> : <ChevronRight size={14} />} {row.host}
            <small>{t('{0} requests', count)}</small>
          </>
        ) : child ? (
          `${row.method} ${pathOf(row)}`
        ) : (
          <>
            {row.host}
            <small>{http ? `${row.method} ${pathOf(row)}` : portOf(row)}</small>
          </>
        )}
      </td>
      <td className="capture-app" title={row.metadata?.process_path || process}>
        {!child && (
          <>
            {process || '—'}
            <small className="num">{row.connection?.source}</small>
          </>
        )}
      </td>
      <td>
        {!child && nameOf(row.protocol)}
        {!count && http && (
          <small style={{ color: row.status >= 400 || row.error ? 'var(--danger)' : undefined }}>{row.status || (row.error ? t('Failed') : '—')}</small>
        )}
        {!http && row.connection && <small>{row.connection.network.toUpperCase()}</small>}
      </td>
    </>
  );
}

export function CaptureTraffic({ status, onStatus }: { status: CaptureStatus | null; onStatus: (next: CaptureStatus) => void }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const visible = useDocumentVisible();
  const { update } = useSettings();
  const [filter, setFilter] = useState<CaptureFilter>(NO_FILTER);
  const [rows, setRows] = useState<CaptureSummary[]>([]);
  const [apps, setApps] = useState<string[]>([]);
  const [more, setMore] = useState(false);
  const [max, setMax] = useState(PAGE);
  const [selected, setSelected] = useState<CaptureSummary | null>(null);
  const [frames, setFrames] = useState<CapturedFrame[]>([]);
  const [framesCapped, setFramesCapped] = useState(false);
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(new Set());
  const current = useRef<number | null>(null);
  current.current = selected?.id ?? null;
  const wasHidden = useRef(false);
  const set = (patch: Partial<CaptureFilter>) => setFilter((prev) => ({ ...prev, ...patch }));

  const load = useCallback(async () => {
    const { search, protocol, process, decrypted } = filter;
    const res = await attempt(() =>
      caliboxApi.getCaptureRequests(api, { search: search.trim(), protocol, process, mitm: decrypted || undefined, limit: max }),
    );
    if (!res) return;
    setMore(res.requests.length === max);
    setRows(res.requests.filter((r) => matches(r, filter)));
    setApps((prev) => [...new Set([...prev, ...res.requests.map(processOf)])].filter(Boolean).sort());
  }, [api, filter, max]);
  const loadRef = useRef(load);
  loadRef.current = load;
  useEffect(() => {
    const timer = setTimeout(() => void load(), 200);
    return () => clearTimeout(timer);
  }, [load]);
  useRefresh(load);

  const onFrames = useCallback((id: number, next: CapturedFrame[]) => {
    if (current.current === id) {
      setFramesCapped(false);
      setFrames((prev) => appendFrames(prev, next));
    }
  }, []);
  // Busy connections change many times a second.
  useEffect(() => {
    if (!visible) {
      wasHidden.current = true;
      return;
    }
    if (wasHidden.current) {
      wasHidden.current = false;
      void loadRef.current();
    }
    let changed = new Map<number, CaptureSummary>();
    let live: CapturedFrame[] = [];
    let lagged = false;
    const stop = caliboxApi.subscribeCapture(api, {
      onExchange: (item) => changed.set(item.id, item),
      onFrame: (id, frame) => {
        if (current.current === id && live.length < MAX_LIVE_FRAMES) live.push(frame);
      },
      onLagged: () => {
        lagged = true;
      },
    });
    const timer = setInterval(() => {
      if (lagged) {
        lagged = false;
        void loadRef.current();
      }
      if (changed.size > 0) {
        const items = changed;
        changed = new Map();
        setRows((prev) => merge(prev, items.values(), filter, max));
        setSelected((prev) => (prev && items.get(prev.id)) || prev);
        setApps((prev) => {
          const next = [...items.values()].map(processOf).filter((name) => name && !prev.includes(name));
          return next.length ? [...new Set([...prev, ...next])].sort() : prev;
        });
      }
      if (live.length > 0) {
        const next = live.filter((f) => f.exchange_id === current.current);
        live = [];
        // A gap means that earlier ones are not loaded yet.
        setFrames((prev) => {
          if (prev.length >= MAX_LIVE_FRAMES) return prev;
          if ((prev[prev.length - 1]?.seq ?? 0) + 1 < (next[0]?.seq ?? Infinity)) return prev;
          return appendFrames(prev, next.slice(0, MAX_LIVE_FRAMES - prev.length));
        });
      }
    }, 300);
    return () => {
      clearInterval(timer);
      stop();
    };
  }, [api, filter, max, visible]);

  const groups = useMemo(() => byConnection(rows), [rows]);
  const pick = (row: CaptureSummary | null) => {
    setFrames([]);
    setSelected(row?.id === selected?.id ? null : row);
  };
  const setLimit = (value: string) =>
    void attempt(async () => {
      onStatus(await caliboxApi.patchCaptureStatus(api, { max_connection_size: Number(value) }));
      await update({ captureConnectionSize: Number(value) });
    });
  const limit = status?.max_connection_size ?? 0;
  const limits = LIMITS.includes(limit) ? LIMITS : [...LIMITS, limit].sort((a, b) => a - b);
  const toggle = (key: string) =>
    setExpanded((prev) => {
      const next = new Set(prev);
      if (!next.delete(key)) next.add(key);
      return next;
    });

  const tail = (records: CaptureSummary[]) => {
    const [row] = records;
    const sum = (key: 'request_size' | 'response_size') => records.reduce((n, r) => n + r[key], 0);
    const age = records.length > 1 && row.connection?.ended_ms ? row.connection.ended_ms - row.connection.started_ms : row.duration_ms;
    return (
      <>
        <td className="right">
          ↓ {formatBytes(sum('response_size'))}
          <small>↑ {formatBytes(sum('request_size'))}</small>
        </td>
        {selected === null && (
          <td className="right" title={endOf(row, t)}>
            {isOpen(row) && <i className="state-dot" />}
            {shortEnd(row, t)}
            <small>{duration(age)}</small>
          </td>
        )}
      </>
    );
  };
  const line = (row: CaptureSummary, child = false) => (
    <tr key={row.id} className={`clickable ${child ? 'child' : ''} ${selected?.id === row.id ? 'selected' : ''}`} tabIndex={0} onClick={() => pick(row)} onKeyDown={onRowKey(() => pick(row))}>
      <Cells row={row} child={child} />
      {tail([row])}
    </tr>
  );

  return (
    <>
      <div className="row wrap capture-tools">
        <SearchBox value={filter.search} placeholder={t('Host, IP, app or rule')} onChange={(search) => set({ search })} />
        <Select
          label={t('Protocol')}
          value={filter.protocol}
          onChange={(protocol) => set({ protocol })}
          options={[
            { value: '', label: t('Any protocol') },
            { value: 'http,https', label: 'HTTP' },
            { value: 'ws,wss', label: 'WebSocket' },
            { value: 'tls', label: t('TLS, not decrypted') },
            { value: 'quic', label: 'QUIC' },
            { value: 'ssh', label: 'SSH' },
            { value: 'dns', label: 'DNS' },
            { value: 'icmp', label: 'ICMP' },
            { value: 'tcp', label: t('Other TCP') },
            { value: 'udp', label: t('Other UDP') },
          ]}
        />
        <Select
          label={t('App')}
          value={filter.process}
          onChange={(process) => set({ process })}
          options={[{ value: '', label: t('Any app') }, ...apps.map((name) => ({ value: name, label: name }))]}
        />
        <Chip on={filter.open} onClick={() => set({ open: !filter.open })}>
          {t('Open now')}
        </Chip>
        <Chip on={filter.decrypted} onClick={() => set({ decrypted: !filter.decrypted })}>
          {t('Decrypted')}
        </Chip>
        <span className="grow" />
        <Select
          label={t('Saved of each connection')}
          value={String(limit)}
          onChange={setLimit}
          options={limits.map((size) => ({ value: String(size), label: size ? formatBytes(size) : t('No content') }))}
        >
          <span className="clip">{limit ? t('Up to {0} each', formatBytes(limit)) : t('No content')}</span>
        </Select>
        <Button
          icon={t('Clear')}
          disabled={rows.length === 0}
          onClick={() =>
            askConfirm({
              title: t('Clear all captured traffic?'),
              body: t('This cannot be undone.'),
              action: t('Clear'),
              run: async () => {
                await attempt(() => caliboxApi.clearCaptureRequests(api));
                pick(null);
                await load();
              },
            })
          }
        >
          <Trash2 size={16} />
        </Button>
      </div>
      {rows.length === 0 ? (
        filter === NO_FILTER || !status?.capture_enabled ? (
          <Empty title={t('Nothing captured yet')} hint={t('Turn on Capture at the top right to record traffic of any protocol.')} />
        ) : (
          <Empty title={t('Nothing matches')} />
        )
      ) : (
        <div className={selected === null ? 'scroll' : 'split'}>
          <div>
            <table className="table num">
              <thead>
                <tr>
                  <th>{t('Target')}</th>
                  <th className="capture-app" style={{ width: selected ? '26%' : '22%' }}>
                    {t('App')}
                  </th>
                  <th style={{ width: 108 }}>{t('Protocol')}</th>
                  <th className="right" style={{ width: 104 }}>
                    {t('Size')}
                  </th>
                  {selected === null && (
                    <th className="right" style={{ width: 112 }}>
                      {t('State')}
                    </th>
                  )}
                </tr>
              </thead>
              <tbody>
                {groups.map(({ key, records }) =>
                  records.length === 1 ? (
                    line(records[0])
                  ) : (
                    <Fragment key={key}>
                      <tr className="clickable" tabIndex={0} aria-expanded={expanded.has(key)} onClick={() => toggle(key)} onKeyDown={onRowKey(() => toggle(key))}>
                        <Cells row={records[0]} count={records.length} open={expanded.has(key)} />
                        {tail(records)}
                      </tr>
                      {expanded.has(key) && records.map((r) => line(r, true))}
                    </Fragment>
                  ),
                )}
              </tbody>
            </table>
            {more && (
              <div className="row" style={{ justifyContent: 'center', padding: 10 }}>
                <Button onClick={() => setMax((n) => n + PAGE)}>{t('Load more')}</Button>
              </div>
            )}
          </div>
          {selected && (
            <div>
              {framesCapped && (
                <p className="muted" style={{ padding: '0 4px 8px' }}>
                  {t('Live frame stream paused at {0} frames; use Load more to fetch older or remaining frames.', MAX_LIVE_FRAMES)}
                </p>
              )}
              <Detail key={selected.id} row={selected} frames={frames} onFrames={onFrames} />
            </div>
          )}
        </div>
      )}
    </>
  );
}
