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
  const { tr } = useI18n();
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
      encoding === 'base64' ? tr('（二进制内容）', '(binary content)') : body,
      cut && tr('（内容过长，已截断）', '(truncated)'),
    ]
      .filter(Boolean)
      .join('\n\n');
  return (
    <div>
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'overview', label: tr('概要', 'Summary') },
          { value: 'request', label: tr('请求', 'Request') },
          { value: 'response', label: tr('响应', 'Response') },
          ...(item.rewrite_diff ? [{ value: 'diff' as const, label: tr('改写', 'Rewrite') }] : []),
          ...(frames.length ? [{ value: 'frames' as const, label: tr(`数据帧 ${frames.length}`, `Frames ${frames.length}`) }] : []),
        ]}
      />
      {tab === 'overview' && (
        <>
          <KeyValue label={tr('地址', 'URL')}>{fullUrl(item)}</KeyValue>
          <KeyValue label={tr('状态', 'Status')}>
            {item.method} · {item.status || '—'}
          </KeyValue>
          <KeyValue label={tr('耗时', 'Time')}>{item.duration_ms} ms</KeyValue>
          <KeyValue label={tr('大小', 'Size')}>
            {tr('请求', 'request')} {formatBytes(item.request_size)} · {tr('响应', 'response')} {formatBytes(item.response_size)}
          </KeyValue>
          <KeyValue label={tr('处理', 'Handling')}>
            {item.mitm ? tr('已解密', 'decrypted') : tr('未解密', 'not decrypted')}
            {item.rewritten && tr('，已改写', ', rewritten')}
          </KeyValue>
          {item.error && <KeyValue label={tr('错误', 'Error')}>{item.error}</KeyValue>}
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
  const { tr } = useI18n();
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
        <SearchBox value={query} placeholder={tr('搜索地址', 'Search URLs')} onChange={setQuery} />
        <Select
          label={tr('请求方法', 'Method')}
          value={method}
          onChange={setMethod}
          options={['', 'GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'CONNECT'].map((m) => ({ value: m, label: m || tr('全部方法', 'Any method') }))}
        />
        <Chip on={decrypted} onClick={() => setDecrypted((v) => !v)}>
          {tr('只看已解密', 'Decrypted only')}
        </Chip>
        <span className="grow" />
        <Button
          disabled={rows.length === 0}
          onClick={() =>
            askConfirm({
              title: tr('清空抓包记录？', 'Clear captured requests?'),
              body: tr('清空后不能恢复。', 'This cannot be undone.'),
              action: tr('清空', 'Clear'),
              run: async () => {
                await attempt(() => caliboxApi.clearCaptureRequests(api));
                setSelected(null);
                await load();
              },
            })
          }
        >
          {tr('清空', 'Clear')}
        </Button>
      </div>
      {rows.length === 0 ? (
        <Empty title={tr('还没有记录', 'Nothing captured yet')} hint={tr('打开右上角的「抓包」，新的请求会出现在这里。', 'Turn on Capture at the top right to record requests.')} />
      ) : (
        <div className={selected === null ? 'scroll' : 'split'}>
          <div>
            <table className="table num">
              <thead>
                <tr>
                  <th style={{ width: 96 }}>{tr('方法', 'Method')}</th>
                  <th style={{ width: 52 }}>{tr('状态', 'Status')}</th>
                  <th>{tr('地址', 'URL')}</th>
                  <th className="right" style={{ width: 78 }}>
                    {tr('耗时', 'Time')}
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
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [rule, setRule] = useState(EMPTY_RULE);
  const set = (patch: Partial<typeof EMPTY_RULE>) => setRule((prev) => ({ ...prev, ...patch }));
  const actions: Record<string, string> = {
    add: tr('添加或设置', 'Add or set'),
    replace: tr('替换', 'Replace'),
    del: tr('删除', 'Remove'),
    '302': tr('302 跳转', 'Redirect 302'),
    '307': tr('307 跳转', 'Redirect 307'),
    reject: tr('拦截，返回 403', 'Block with 403'),
    'reject-200': tr('拦截，返回空内容', 'Block with empty 200'),
    'reject-dict': tr('拦截，返回 {}', 'Block with {}'),
  };
  const submit = async () => {
    const ok = await attempt(
      () => caliboxApi.createMitmRule(api, { ...rule, name: rule.name.trim() || undefined, enabled: true, priority: 100 }),
      tr('规则已添加', 'Rule added'),
    );
    if (!ok) return;
    await onDone();
    onClose();
  };
  return (
    <Modal
      title={tr('添加改写规则', 'Add a rewrite rule')}
      onClose={onClose}
      footer={
        <>
          <Button onClick={onClose}>{tr('取消', 'Cancel')}</Button>
          <Button kind="primary" disabled={!rule.pattern.trim()} onClick={() => void submit()}>
            {tr('添加', 'Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <Field label={tr('匹配地址（正则）', 'URL pattern (regular expression)')}>
          <input className="input mono" placeholder="^https://example\.com/" value={rule.pattern} onChange={(e) => set({ pattern: e.target.value })} />
        </Field>
        <div className="pair">
          <Field label={tr('改什么', 'Part')}>
            <Select
              className="wide"
              label={tr('改什么', 'What to change')}
              value={rule.kind}
              onChange={(kind) => set({ kind })}
              options={[
                { value: 'request-header', label: tr('请求头', 'Request header') },
                { value: 'response-header', label: tr('响应头', 'Response header') },
                { value: 'url', label: tr('地址', 'URL') },
                { value: 'request-body', label: tr('请求正文', 'Request body') },
                { value: 'response-body', label: tr('响应正文', 'Response body') },
              ]}
            />
          </Field>
          <Field label={tr('怎么改', 'Action')}>
            <Select
              className="wide"
              label={tr('怎么改', 'Action')}
              value={rule.action}
              onChange={(action) => set({ action })}
              options={Object.entries(actions).map(([value, label]) => ({ value, label }))}
            />
          </Field>
        </div>
        <Field label={tr('头部名称、跳转地址或要替换的内容', 'Header name, redirect URL or text to replace')}>
          <input className="input" value={rule.target} onChange={(e) => set({ target: e.target.value })} />
        </Field>
        <Field label={tr('新的值', 'New value')}>
          <input className="input" value={rule.value} onChange={(e) => set({ value: e.target.value })} />
        </Field>
        <Field label={tr('名称（可不填）', 'Name (optional)')}>
          <input className="input" value={rule.name} onChange={(e) => set({ name: e.target.value })} />
        </Field>
      </div>
    </Modal>
  );
}

function Decrypt() {
  const { tr } = useI18n();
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
          <Field label={tr('要解密的域名，每行一个', 'Hosts to decrypt, one per line')}>
            <textarea className="input" style={{ height: 130 }} placeholder="*.example.com" value={hosts} onChange={(e) => setHosts(e.target.value)} />
          </Field>
          <Field label={tr('从不解密的域名', 'Hosts never decrypted')}>
            <textarea className="input" style={{ height: 130 }} value={excluded} onChange={(e) => setExcluded(e.target.value)} />
          </Field>
        </div>
        <div className="row" style={{ marginTop: 10 }}>
          <Button
            kind="primary"
            onClick={() =>
              void attempt(
                async () => show(await caliboxApi.putMitmHosts(api, { hosts: toLines(hosts), excluded_hosts: toLines(excluded) })),
                tr('已保存', 'Saved'),
              )
            }
          >
            {tr('保存', 'Save')}
          </Button>
          {Boolean(view?.static_hosts?.length) && (
            <span className="muted">
              {tr(`配置文件里另有 ${view?.static_hosts.length} 个`, `${view?.static_hosts.length} more in the profile`)}
            </span>
          )}
        </div>
      </section>
      <section>
        <div className="subhead">
          {tr('改写规则', 'Rewrite rules')}
          <Button small onClick={() => setAdding(true)}>
            <Plus size={13} />
            {tr('添加', 'Add')}
          </Button>
        </div>
        {rules.length === 0 ? (
          <p className="muted">{tr('还没有改写规则。', 'No rewrite rules yet.')}</p>
        ) : (
          <table className="table">
            <tbody>
              {rules.map((r) => (
                <tr key={r.id}>
                  <td style={{ width: 54 }}>
                    <Switch
                      checked={r.enabled}
                      label={tr(`启用 ${r.name}`, `Enable ${r.name}`)}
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
                      icon={tr('删除', 'Delete')}
                      onClick={() =>
                        askConfirm({
                          title: tr('删除这条改写规则？', 'Delete this rewrite rule?'),
                          body: r.name,
                          action: tr('删除', 'Delete'),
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
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [info, setInfo] = useState<CaInfo | null>(null);
  useEffect(() => void attempt(() => caliboxApi.getMitmCaInfo(api)).then((i) => i && setInfo(i)), [api]);
  const day = (value: string | null | undefined) => (value ? formatDateYmd(new Date(value)) : '—');
  return (
    <div className="narrow stack">
      <p className="muted">
        {tr('把这张证书装进系统或浏览器并设为信任，才能解密 HTTPS。', 'Install and trust this certificate in your system or browser to decrypt HTTPS.')}
      </p>
      {info && (
        <div>
          <KeyValue label={tr('名称', 'Name')}>{info.common_name}</KeyValue>
          <KeyValue label={tr('指纹', 'Fingerprint')}>
            <span className="mono">{info.fingerprint ?? '—'}</span>
          </KeyValue>
          <KeyValue label={tr('有效期', 'Valid')}>
            {day(info.not_before)} – {day(info.not_after)}
          </KeyValue>
          <KeyValue label={tr('来源', 'Source')}>{info.source}</KeyValue>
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
              notify(tr('证书已导出', 'Certificate exported'), 'success');
            })
          }
        >
          {tr('导出证书', 'Export certificate')}
        </Button>
        <Button
          kind="danger"
          onClick={() =>
            askConfirm({
              title: tr('重新生成证书？', 'Generate a new certificate?'),
              body: tr('旧证书会失效，装过它的设备都要重新安装。', 'The old one stops working. Every device that has it needs the new one.'),
              action: tr('重新生成', 'Generate'),
              run: () => attempt(async () => setInfo(await caliboxApi.regenerateMitmCa(api)), tr('已生成新证书', 'New certificate ready')),
            })
          }
        >
          {tr('重新生成', 'Generate new')}
        </Button>
      </div>
    </div>
  );
}

export function CapturePage() {
  const { tr } = useI18n();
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

  const title = tr('抓包', 'Capture');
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
            {tr('抓包', 'Capture')}
            <Switch checked={status?.capture_enabled ?? false} label={tr('抓包', 'Capture')} onChange={(v) => toggle({ capture_enabled: v })} />
          </span>
          <span className="row" style={{ marginLeft: 12 }}>
            {tr('解密 HTTPS', 'Decrypt HTTPS')}
            <Switch checked={status?.mitm_enabled ?? false} label={tr('解密 HTTPS', 'Decrypt HTTPS')} onChange={(v) => toggle({ mitm_enabled: v })} />
          </span>
        </>
      }
    >
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'requests', label: tr('请求', 'Requests') },
          { value: 'decrypt', label: tr('解密和改写', 'Decrypt and rewrite') },
          { value: 'certificate', label: tr('证书', 'Certificate') },
        ]}
      />
      {tab === 'requests' && <Requests />}
      {tab === 'decrypt' && <Decrypt />}
      {tab === 'certificate' && <Certificate />}
    </Page>
  );
}
