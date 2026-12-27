import { save } from '@tauri-apps/plugin-dialog';
import { useAtomValue, useSetAtom } from 'jotai';
import { Plus, Trash2 } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, Chip, CoreStopped, Empty, Field, KeyValue, Modal, Page, SearchBox, Select, Switch, Tabs } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt, captureActiveAtom, notify } from '~/store/app';
import type {
  CaInfo,
  CapturedExchange,
  CapturedFrame,
  CaptureStatus,
  CaptureSummary,
  DynamicMitmRule,
  MitmHostsView,
} from '~/types/calibox';
import { formatBytes, formatDateYmd } from '~/utils/format';

const pathOf = (r: { url: string }) => r.url.replace(/^\w+:\/\/[^/]+/, '') || '/';
const fullUrl = (r: { scheme: string; host: string; url: string }) => (/^\w+:\/\//.test(r.url) ? r.url : `${r.scheme}://${r.host}${r.url}`);
const toLines = (text: string) =>
  text
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean);

function Detail({ id, frames, onFrames }: { id: number; frames: CapturedFrame[]; onFrames: (frames: CapturedFrame[]) => void }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [tab, setTab] = useState<'overview' | 'request' | 'response' | 'diff' | 'frames'>('overview');
  const [item, setItem] = useState<CapturedExchange | null>(null);
  useEffect(() => {
    let current = true;
    void attempt(() => caliboxApi.getCaptureDetail(api, id)).then((d) => current && d && setItem(d));
    void caliboxApi.getCaptureFrames(api, id).then((f) => current && onFrames(f.frames ?? []), () => {});
    return () => {
      current = false;
    };
  }, [api, id, onFrames]);
  if (!item) return <div />;
  const message = (headers: [string, string][], body: string | null, encoding: string, cut: boolean) =>
    [
      headers.map(([k, v]) => `${k}: ${v}`).join('\n'),
      encoding === 'base64' ? t('(binary content)') : body,
      cut && t('(truncated)'),
    ]
      .filter(Boolean)
      .join('\n\n');
  return (
    <div>
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'overview', label: t('Summary') },
          { value: 'request', label: t('Request') },
          { value: 'response', label: t('Response') },
          ...(item.rewrite_diff ? [{ value: 'diff' as const, label: t('Rewrite') }] : []),
          ...(frames.length ? [{ value: 'frames' as const, label: t('Frames {0}', frames.length) }] : []),
        ]}
      />
      {tab === 'overview' && (
        <>
          <KeyValue label={t('URL')}>{fullUrl(item)}</KeyValue>
          <KeyValue label={t('Status')}>
            {item.method} · {item.status || '—'}
          </KeyValue>
          <KeyValue label={t('Duration')}>{item.duration_ms} ms</KeyValue>
          <KeyValue label={t('Size')}>
            {t('request')} {formatBytes(item.request_size)} · {t('response')} {formatBytes(item.response_size)}
          </KeyValue>
          <KeyValue label={t('Handling')}>
            {item.mitm ? t('decrypted') : t('not decrypted')}
            {item.rewritten && t(', rewritten')}
          </KeyValue>
          {item.error && <KeyValue label={t('Error')}>{item.error}</KeyValue>}
        </>
      )}
      {tab === 'request' && (
        <div className="code">{message(item.request_headers, item.request_body, item.request_body_encoding, item.request_body_truncated)}</div>
      )}
      {tab === 'response' && (
        <div className="code">{message(item.response_headers, item.response_body, item.response_body_encoding, item.response_body_truncated)}</div>
      )}
      {tab === 'diff' && <div className="code">{JSON.stringify(item.rewrite_diff, null, 2)}</div>}
      {tab === 'frames' &&
        frames.map((f) => (
          <div key={f.seq} style={{ marginBottom: 8 }}>
            <small className="muted num">
              #{f.seq} {f.direction} · {f.opcode || f.protocol_tag} · {formatBytes(f.length)}
            </small>
            <div className="code">{f.text_preview ?? f.summary}</div>
          </div>
        ))}
    </div>
  );
}

function Requests() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [query, setQuery] = useState('');
  const [method, setMethod] = useState('');
  const [decrypted, setDecrypted] = useState(false);
  const [rows, setRows] = useState<CaptureSummary[]>([]);
  const [selected, setSelected] = useState<number | null>(null);
  const [frames, setFrames] = useState<CapturedFrame[]>([]);
  const current = useRef(selected);
  current.current = selected;

  const load = useCallback(async () => {
    const res = await attempt(() =>
      caliboxApi.getCaptureRequests(api, { q: query.trim(), method, mitm: decrypted || undefined, limit: 200 }),
    );
    if (res) setRows(res.requests);
  }, [api, query, method, decrypted]);
  useEffect(() => {
    const timer = setTimeout(() => void load(), 200);
    return () => clearTimeout(timer);
  }, [load]);
  useRefresh(load);

  useEffect(() => {
    const q = query.trim().toLowerCase();
    const matches = (r: CaptureSummary) =>
      (!method || r.method === method) && (!decrypted || r.mitm) && (!q || `${r.host}${r.url}`.toLowerCase().includes(q));
    return caliboxApi.subscribeCapture(api, {
      onExchange: (item) => {
        if (matches(item)) setRows((prev) => [item, ...prev.filter((p) => p.id !== item.id)].slice(0, 300));
      },
      onFrame: (id, frame) => {
        if (current.current === id) setFrames((prev) => [...prev, frame].slice(-300));
      },
    });
  }, [api, query, method, decrypted]);

  return (
    <>
      <div className="row wrap" style={{ paddingBottom: 10 }}>
        <SearchBox value={query} placeholder={t('Search URLs')} onChange={setQuery} />
        <Select
          label={t('Method')}
          value={method}
          onChange={setMethod}
          options={['', 'GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'CONNECT'].map((m) => ({ value: m, label: m || t('Any method') }))}
        />
        <Chip on={decrypted} onClick={() => setDecrypted((v) => !v)}>
          {t('Decrypted only')}
        </Chip>
        <span className="grow" />
        <Button
          disabled={rows.length === 0}
          onClick={() =>
            askConfirm({
              title: t('Clear captured requests?'),
              body: t('This cannot be undone.'),
              action: t('Clear'),
              run: async () => {
                await attempt(() => caliboxApi.clearCaptureRequests(api));
                setSelected(null);
                await load();
              },
            })
          }
        >
          {t('Clear')}
        </Button>
      </div>
      {rows.length === 0 ? (
        <Empty title={t('Nothing captured yet')} hint={t('Turn on Capture at the top right to record requests.')} />
      ) : (
        <div className={selected === null ? 'scroll' : 'split'}>
          <div>
            <table className="table num">
              <thead>
                <tr>
                  <th style={{ width: 96 }}>{t('Method')}</th>
                  <th style={{ width: 52 }}>{t('Status')}</th>
                  <th>{t('URL')}</th>
                  <th className="right" style={{ width: 78 }}>
                    {t('Duration')}
                  </th>
                </tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id} className={`clickable ${selected === r.id ? 'selected' : ''}`} onClick={() => {
                    setFrames([]);
                    setSelected(selected === r.id ? null : r.id);
                  }}>
                    <td>{r.method}</td>
                    <td style={{ color: r.status >= 400 || r.error ? 'var(--danger)' : undefined }}>{r.status || '—'}</td>
                    <td title={fullUrl(r)}>
                      {r.host}
                      <small>{pathOf(r)}</small>
                    </td>
                    <td className="right muted">{r.duration_ms} ms</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {selected !== null && <Detail key={selected} id={selected} frames={frames} onFrames={setFrames} />}
        </div>
      )}
    </>
  );
}

const EMPTY_RULE = { name: '', kind: 'request-header', pattern: '', action: 'add', target: '', value: '' };

function RewriteDialog({ onClose, onDone }: { onClose: () => void; onDone: () => Promise<void> }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [rule, setRule] = useState(EMPTY_RULE);
  const set = (patch: Partial<typeof EMPTY_RULE>) => setRule((prev) => ({ ...prev, ...patch }));
  const actions: Record<string, string> = {
    add: t('Add or set'),
    replace: t('Replace'),
    del: t('Delete'),
    '302': t('Redirect 302'),
    '307': t('Redirect 307'),
    reject: t('Block with 403'),
    'reject-200': t('Block with empty 200'),
    'reject-dict': t('Block with {}'),
  };
  const submit = async () => {
    const ok = await attempt(
      () => caliboxApi.createMitmRule(api, { ...rule, name: rule.name.trim() || undefined, enabled: true, priority: 100 }),
      t('Rule added'),
    );
    if (!ok) return;
    await onDone();
    onClose();
  };
  return (
    <Modal
      title={t('Add a rewrite rule')}
      onClose={onClose}
      footer={
        <>
          <Button onClick={onClose}>{t('Cancel')}</Button>
          <Button kind="primary" disabled={!rule.pattern.trim()} onClick={() => void submit()}>
            {t('Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <Field label={t('URL pattern (regular expression)')}>
          <input className="input mono" placeholder="^https://example\.com/" value={rule.pattern} onChange={(e) => set({ pattern: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={t('Part')}>
            <Select
              className="wide"
              label={t('What to change')}
              value={rule.kind}
              onChange={(kind) => set({ kind })}
              options={[
                { value: 'request-header', label: t('Request header') },
                { value: 'response-header', label: t('Response header') },
                { value: 'url', label: t('URL') },
                { value: 'request-body', label: t('Request body') },
                { value: 'response-body', label: t('Response body') },
              ]}
            />
          </Field>
          <Field label={t('Action')}>
            <Select
              className="wide"
              label={t('Action')}
              value={rule.action}
              onChange={(action) => set({ action })}
              options={Object.entries(actions).map(([value, label]) => ({ value, label }))}
            />
          </Field>
        </div>
        <Field label={t('Header name, redirect URL or text to replace')}>
          <input className="input" value={rule.target} onChange={(e) => set({ target: e.target.value })} />
        </Field>
        <Field label={t('New value')}>
          <input className="input" value={rule.value} onChange={(e) => set({ value: e.target.value })} />
        </Field>
        <Field label={t('Name (optional)')}>
          <input className="input" value={rule.name} onChange={(e) => set({ name: e.target.value })} />
        </Field>
      </div>
    </Modal>
  );
}

function Decrypt() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [view, setView] = useState<MitmHostsView | null>(null);
  const [hosts, setHosts] = useState('');
  const [excluded, setExcluded] = useState('');
  const [rules, setRules] = useState<DynamicMitmRule[]>([]);
  const [adding, setAdding] = useState(false);

  const show = (h: MitmHostsView) => {
    setView(h);
    setHosts((h.hosts ?? []).join('\n'));
    setExcluded((h.excluded_hosts ?? []).join('\n'));
  };
  const loadRules = useCallback(async () => {
    const res = await attempt(() => caliboxApi.getMitmRules(api));
    if (res) setRules(res.rules ?? []);
  }, [api]);
  useEffect(() => {
    void attempt(() => caliboxApi.getMitmHosts(api)).then((h) => h && show(h));
    void loadRules();
  }, [api, loadRules]);
  const change = async (action: () => Promise<unknown>) => {
    await attempt(action);
    await loadRules();
  };

  return (
    <div className="scroll">
      <section className="section">
        <div className="pair">
          <Field label={t('Hosts to decrypt, one per line')}>
            <textarea className="input" style={{ height: 130 }} placeholder="*.example.com" value={hosts} onChange={(e) => setHosts(e.target.value)} />
          </Field>
          <Field label={t('Hosts never decrypted')}>
            <textarea className="input" style={{ height: 130 }} value={excluded} onChange={(e) => setExcluded(e.target.value)} />
          </Field>
        </div>
        <div className="row" style={{ marginTop: 10 }}>
          <Button
            kind="primary"
            onClick={() =>
              void attempt(
                async () => show(await caliboxApi.putMitmHosts(api, { hosts: toLines(hosts), excluded_hosts: toLines(excluded) })),
                t('Saved'),
              )
            }
          >
            {t('Save')}
          </Button>
          {Boolean(view?.static_hosts?.length) && (
            <span className="muted">
              {t('{0} more in the profile', view?.static_hosts.length ?? 0)}
            </span>
          )}
        </div>
      </section>
      <section>
        <div className="subhead">
          {t('Rewrite rules')}
          <Button small onClick={() => setAdding(true)}>
            <Plus size={13} />
            {t('Add')}
          </Button>
        </div>
        {rules.length === 0 ? (
          <p className="muted">{t('No rewrite rules yet.')}</p>
        ) : (
          <table className="table">
            <tbody>
              {rules.map((r) => (
                <tr key={r.id}>
                  <td style={{ width: 54 }}>
                    <Switch
                      checked={r.enabled}
                      label={t('Enable {0}', r.name)}
                      onChange={(enabled) => void change(() => caliboxApi.updateMitmRule(api, r.id, { enabled }))}
                    />
                  </td>
                  <td title={r.pattern ?? ''}>
                    {r.name}
                    <small>{r.pattern}</small>
                  </td>
                  <td>
                    {r.kind || r.rule} · {r.action}
                    <small>{[r.target, r.value].filter(Boolean).join(' → ')}</small>
                  </td>
                  <td className="right" style={{ width: 44 }}>
                    <Button
                      kind="quiet"
                      small
                      icon={t('Delete')}
                      onClick={() =>
                        askConfirm({
                          title: t('Delete this rewrite rule?'),
                          body: r.name,
                          action: t('Delete'),
                          run: () => change(() => caliboxApi.deleteMitmRule(api, r.id)),
                        })
                      }
                    >
                      <Trash2 size={14} />
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
      <AnimatePresence>{adding && <RewriteDialog onClose={() => setAdding(false)} onDone={loadRules} />}</AnimatePresence>
    </div>
  );
}

function Certificate() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [info, setInfo] = useState<CaInfo | null>(null);
  useEffect(() => void attempt(() => caliboxApi.getMitmCaInfo(api)).then((i) => i && setInfo(i)), [api]);
  const day = (value: string | null | undefined) => (value ? formatDateYmd(new Date(value)) : '—');
  return (
    <div className="narrow stack">
      <p className="muted">
        {t('Install and trust this certificate in your system or browser to decrypt HTTPS.')}
      </p>
      {info && (
        <div>
          <KeyValue label={t('Name')}>{info.common_name}</KeyValue>
          <KeyValue label={t('Fingerprint')}>
            <span className="mono">{info.fingerprint ?? '—'}</span>
          </KeyValue>
          <KeyValue label={t('Valid')}>
            {day(info.not_before)} – {day(info.not_after)}
          </KeyValue>
          <KeyValue label={t('Source')}>{info.source}</KeyValue>
        </div>
      )}
      <div className="row">
        <Button
          kind="primary"
          onClick={() =>
            void attempt(async () => {
              const pem = await caliboxApi.fetchMitmCaPem(api);
              const dest = await save({ defaultPath: 'calibox-mitm-ca.crt' });
              if (!dest) return;
              await tauriApi.exportTextFile(dest, pem);
              notify(t('Certificate exported'), 'success');
            })
          }
        >
          {t('Export certificate')}
        </Button>
        <Button
          kind="danger"
          onClick={() =>
            askConfirm({
              title: t('Generate a new certificate?'),
              body: t('The old one stops working. Every device that has it needs the new one.'),
              action: t('Generate'),
              run: () => attempt(async () => setInfo(await caliboxApi.regenerateMitmCa(api)), t('New certificate ready')),
            })
          }
        >
          {t('Generate new')}
        </Button>
      </div>
    </div>
  );
}

export function CapturePage() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const setActive = useSetAtom(captureActiveAtom);
  const [status, setStatus] = useState<CaptureStatus | null>(null);
  const [tab, setTab] = useState<'requests' | 'decrypt' | 'certificate'>('requests');

  const show = useCallback(
    (next: CaptureStatus) => {
      setStatus(next);
      setActive(next.capture_enabled || next.mitm_enabled);
    },
    [setActive],
  );
  useEffect(() => {
    if (running) void caliboxApi.getCaptureStatus(api).then(show, () => {});
  }, [api, running, show]);

  const title = t('Capture');
  if (!running) return <CoreStopped title={title} />;
  const toggle = (patch: { capture_enabled?: boolean; mitm_enabled?: boolean }) =>
    void attempt(async () => show(await caliboxApi.patchCaptureStatus(api, patch)));

  return (
    <Page
      fill
      title={title}
      tools={
        <>
          <span className="row">
            {t('Capture')}
            <Switch checked={status?.capture_enabled ?? false} label={t('Capture')} onChange={(v) => toggle({ capture_enabled: v })} />
          </span>
          <span className="row" style={{ marginLeft: 12 }}>
            {t('Decrypt HTTPS')}
            <Switch checked={status?.mitm_enabled ?? false} label={t('Decrypt HTTPS')} onChange={(v) => toggle({ mitm_enabled: v })} />
          </span>
        </>
      }
    >
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'requests', label: t('Requests') },
          { value: 'decrypt', label: t('Decrypt and rewrite') },
          { value: 'certificate', label: t('Certificate') },
        ]}
      />
      {tab === 'requests' && <Requests />}
      {tab === 'decrypt' && <Decrypt />}
      {tab === 'certificate' && <Certificate />}
    </Page>
  );
}
