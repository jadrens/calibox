import { save } from '@tauri-apps/plugin-dialog';
import { useAtomValue, useSetAtom } from 'jotai';
import { Download, Plus, Radar, RefreshCw, ShieldCheck, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, EmptyState, KeyValueRow, Modal, Segmented, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, captureActiveAtom, coreStatusAtom, notify } from '~/store/app';
import type {
  CaInfo,
  CaptureStatus,
  CaptureSummary,
  CapturedExchange,
  CapturedFrame,
  DynamicMitmRule,
  MitmHostsView,
} from '~/types/calibox';
import { formatBytes, formatDateYmd } from '~/utils/format';

type SubTab = 'requests' | 'mitm' | 'ca';
type DetailTab = 'overview' | 'request' | 'response' | 'diff' | 'frames';

function formatCaptureUrl(scheme: string | undefined, host: string, url: string): string {
  if (url.includes('://')) return url;
  const prefix = scheme ? `${scheme}://${host}` : host;
  return `${prefix}${url.startsWith('/') ? '' : '/'}${url}`;
}

function formatCompactCapturePath(host: string, url: string): string {
  if (url.includes('://')) {
    return url.replace(/^https?:\/\//i, '');
  }
  return `${host}${url}`;
}

export function CapturePage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const setCaptureActive = useSetAtom(captureActiveAtom);
  const isRunning = coreStatus.state === 'running';

  const [tab, setTab] = useState<SubTab>('requests');
  const [status, setStatus] = useState<CaptureStatus | null>(null);
  const [requests, setRequests] = useState<CaptureSummary[]>([]);
  const [query, setQuery] = useState('');
  const [methodFilter, setMethodFilter] = useState('');
  const [mitmOnly, setMitmOnly] = useState(false);

  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [detail, setDetail] = useState<CapturedExchange | null>(null);
  const [frames, setFrames] = useState<CapturedFrame[]>([]);
  const [detailTab, setDetailTab] = useState<DetailTab>('overview');

  const [hostsView, setHostsView] = useState<MitmHostsView | null>(null);
  const [hostsText, setHostsText] = useState('');
  const [excludedText, setExcludedText] = useState('');
  const [mitmRules, setMitmRules] = useState<DynamicMitmRule[]>([]);
  const [ruleModalOpen, setRuleModalOpen] = useState(false);
  const [ruleDraft, setRuleDraft] = useState({
    name: '',
    kind: 'request-header',
    pattern: '',
    action: 'add',
    target: '',
    value: '',
  });

  const [caInfo, setCaInfo] = useState<CaInfo | null>(null);
  const [confirmClearOpen, setConfirmClearOpen] = useState(false);
  const [confirmDeleteRule, setConfirmDeleteRule] = useState<DynamicMitmRule | null>(null);

  const loadStatus = useCallback(async () => {
    if (!isRunning) return;
    try {
      const st = await caliboxApi.getCaptureStatus(apiConfig);
      setStatus(st);
      setCaptureActive(Boolean(st.capture_enabled || st.mitm_enabled));
    } catch {
      // ignore if capture disabled
    }
  }, [apiConfig, isRunning, setCaptureActive]);

  const loadRequests = useCallback(async () => {
    if (!isRunning) return;
    try {
      const res = await caliboxApi.getCaptureRequests(apiConfig, {
        q: query.trim(),
        method: methodFilter,
        mitm: mitmOnly ? true : undefined,
        limit: 200,
      });
      setRequests(res.requests ?? []);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning, query, methodFilter, mitmOnly]);

  const loadMitm = useCallback(async () => {
    if (!isRunning) return;
    try {
      const [h, r] = await Promise.all([
        caliboxApi.getMitmHosts(apiConfig),
        caliboxApi.getMitmRules(apiConfig),
      ]);
      setHostsView(h);
      setHostsText((h.hosts ?? []).join('\n'));
      setExcludedText((h.excluded_hosts ?? []).join('\n'));
      setMitmRules(r.rules ?? []);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  const loadCa = useCallback(async () => {
    if (!isRunning) return;
    try {
      setCaInfo(await caliboxApi.getMitmCaInfo(apiConfig));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    void loadStatus();
    if (tab === 'requests') void loadRequests();
    else if (tab === 'mitm') void loadMitm();
    else if (tab === 'ca') void loadCa();
  }, [tab, loadStatus, loadRequests, loadMitm, loadCa]);

  useEffect(() => {
    if (!isRunning || tab !== 'requests') return;
    const unsub = caliboxApi.subscribeCapture(apiConfig, {
      onExchange: (item) => {
        setRequests((prev) => [item, ...prev.filter((p) => p.id !== item.id)].slice(0, 300));
      },
      onFrame: (exId, frame) => {
        if (selectedId === exId) {
          setFrames((prev) => [...prev, frame].slice(-300));
        }
      },
    });
    return () => unsub();
  }, [apiConfig, isRunning, tab, selectedId]);

  const openDetail = async (id: number) => {
    setSelectedId(id);
    setDetailTab('overview');
    try {
      const [d, f] = await Promise.all([
        caliboxApi.getCaptureDetail(apiConfig, id),
        caliboxApi.getCaptureFrames(apiConfig, id).catch(() => ({ frames: [] })),
      ]);
      setDetail(d);
      setFrames(f.frames ?? []);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const toggleStatus = async (patch: { capture_enabled?: boolean; mitm_enabled?: boolean }) => {
    try {
      const next = await caliboxApi.patchCaptureStatus(apiConfig, patch);
      setStatus(next);
      setCaptureActive(Boolean(next.capture_enabled || next.mitm_enabled));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleSaveHosts = async () => {
    try {
      const hosts = hostsText
        .split('\n')
        .map((s) => s.trim())
        .filter(Boolean);
      const excluded_hosts = excludedText
        .split('\n')
        .map((s) => s.trim())
        .filter(Boolean);
      const updated = await caliboxApi.putMitmHosts(apiConfig, { hosts, excluded_hosts });
      setHostsView(updated);
      notify(isZh ? '解密域名列表已保存' : 'MITM hosts saved', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleDownloadCa = async () => {
    try {
      const pem = await caliboxApi.fetchMitmCaPem(apiConfig);
      const dest = await save({ defaultPath: 'calibox-mitm-ca.crt' });
      if (dest) {
        await tauriApi.exportTextFile(dest, pem);
        notify(isZh ? '根证书已导出' : 'Root CA certificate saved', 'success');
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState
            icon={<Radar size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后可在此录制请求与配置解密改写规则。' : 'Start the core in Overview to capture traffic and configure MITM.'}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <Card>
        <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
          <div className="toolbar-row" style={{ gap: 16 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600 }}>
              <Switch
                checked={Boolean(status?.capture_enabled)}
                ariaLabel={isZh ? '开启或关闭请求抓包' : 'Toggle traffic capture'}
                onChange={(v) => void toggleStatus({ capture_enabled: v })}
              />
              <span>{isZh ? '请求抓包' : 'Traffic Capture'}</span>
            </div>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600 }}>
              <Switch
                checked={Boolean(status?.mitm_enabled)}
                ariaLabel={isZh ? '开启或关闭解密改写' : 'Toggle HTTPS MITM'}
                onChange={(v) => void toggleStatus({ mitm_enabled: v })}
              />
              <span>{isZh ? '解密改写' : 'HTTPS MITM'}</span>
            </div>
            {status && (
              <Badge className="tabular">
                {status.captured_count} / {status.max_entries}
              </Badge>
            )}
          </div>
          <Segmented
            value={tab}
            ariaLabel={isZh ? '抓包视图切换' : 'Capture section'}
            onChange={setTab}
            options={[
              { value: 'requests', label: isZh ? '抓包记录' : 'Requests' },
              { value: 'mitm', label: isZh ? '域名与改写' : 'Hosts & Rewrites' },
              { value: 'ca', label: isZh ? '根证书' : 'Root CA' },
            ]}
          />
        </div>
      </Card>

      {tab === 'requests' && (
        <>
          <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
            <div className="toolbar-row" style={{ flex: '1 1 280px' }}>
              <input
                className="m-input"
                data-search-input="true"
                style={{ width: 220, maxWidth: '100%' }}
                placeholder={isZh ? '搜索网址或域名…' : 'Search URL or host...'}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
              <select
                aria-label={isZh ? '请求方法筛选' : 'Filter by HTTP method'}
                value={methodFilter}
                onChange={(e) => setMethodFilter(e.target.value)}
              >
                <option value="">{isZh ? '全部方法' : 'All Methods'}</option>
                {['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'CONNECT'].map((m) => (
                  <option key={m} value={m}>
                    {m}
                  </option>
                ))}
              </select>
              <Button
                size="sm"
                variant="outline"
                aria-pressed={mitmOnly}
                style={
                  mitmOnly
                    ? { background: 'var(--accent-soft)', color: 'var(--on-accent-soft)', borderColor: 'var(--accent)' }
                    : undefined
                }
                onClick={() => setMitmOnly((v) => !v)}
              >
                {isZh ? '仅看已解密' : 'Decrypted Only'}
              </Button>
              <Button
                size="icon"
                variant="outline"
                title={isZh ? '刷新抓包记录' : 'Refresh requests'}
                aria-label={isZh ? '刷新抓包记录' : 'Refresh requests'}
                onClick={() => void loadRequests()}
              >
                <RefreshCw size={14} />
              </Button>
            </div>
            <Button
              size="sm"
              variant="danger"
              disabled={requests.length === 0}
              onClick={() => setConfirmClearOpen(true)}
            >
              <Trash2 size={13} />
              {isZh ? '清空记录' : 'Clear'}
            </Button>
          </div>

          <div className="capture-split">
            <Card style={{ padding: '10px 12px' }}>
              {requests.length === 0 ? (
                <EmptyState title={isZh ? '暂无抓包记录' : 'No captured requests'} />
              ) : (
                <div className="data-table-wrap" style={{ maxHeight: 540, overflowY: 'auto' }}>
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th style={{ width: 80 }}>{isZh ? '方法' : 'Method'}</th>
                        <th className="num" style={{ width: 68 }}>{isZh ? '状态' : 'Status'}</th>
                        <th>{isZh ? '请求地址' : 'URL'}</th>
                        <th className="num" style={{ width: 74 }}>{isZh ? '耗时' : 'Time'}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {requests.map((r) => {
                        const displayUrl = formatCompactCapturePath(r.host, r.url);
                        return (
                          <tr
                            key={r.id}
                            style={{
                              cursor: 'pointer',
                              background: selectedId === r.id ? 'var(--accent-soft)' : undefined,
                            }}
                            onClick={() => void openDetail(r.id)}
                          >
                            <td>
                              <Badge>{r.method}</Badge>
                            </td>
                            <td className="num">
                              <Badge
                                tone={
                                  r.status >= 400
                                    ? 'danger'
                                    : r.status >= 200 && r.status < 300
                                      ? 'success'
                                      : 'default'
                                }
                              >
                                {r.status || '—'}
                              </Badge>
                            </td>
                            <td className="mono" title={displayUrl}>
                              {displayUrl}
                            </td>
                            <td className="num">{r.duration_ms} ms</td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              )}
            </Card>

            <Card
              style={
                !detail
                  ? {
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      minHeight: 320,
                    }
                  : undefined
              }
            >
              {!detail ? (
                <EmptyState title={isZh ? '选择左侧请求查看报文详情' : 'Select a request to inspect'} />
              ) : (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
                    <Segmented
                      value={detailTab}
                      ariaLabel={isZh ? '报文详情分页' : 'Request detail tabs'}
                      onChange={setDetailTab}
                      options={[
                        { value: 'overview', label: isZh ? '概览' : 'Overview' },
                        { value: 'request', label: isZh ? '请求' : 'Request' },
                        { value: 'response', label: isZh ? '响应' : 'Response' },
                        { value: 'diff', label: isZh ? '改写' : 'Diff' },
                        {
                          value: 'frames',
                          label: isZh ? `数据帧（${frames.length}）` : `Frames (${frames.length})`,
                        },
                      ]}
                    />
                  </div>
                  {detailTab === 'overview' && (
                    <div>
                      <KeyValueRow
                        label={isZh ? '完整地址' : 'URL'}
                        value={formatCaptureUrl(detail.scheme, detail.host, detail.url)}
                      />
                      <KeyValueRow
                        label={isZh ? '方法与状态' : 'Method / Status'}
                        value={`${detail.method} / ${detail.status}`}
                      />
                      <KeyValueRow
                        label={isZh ? '响应耗时' : 'Duration'}
                        value={`${detail.duration_ms} ms`}
                      />
                      <KeyValueRow
                        label={isZh ? '请求 / 响应大小' : 'Req / Res Size'}
                        value={`${formatBytes(detail.request_size)} / ${formatBytes(detail.response_size)}`}
                      />
                      <KeyValueRow
                        label={isZh ? '解密 / 改写状态' : 'Decrypted / Rewritten'}
                        value={
                          isZh
                            ? `${detail.mitm ? '已解密' : '未解密'} / ${detail.rewritten ? '已改写' : '原样'}`
                            : `${detail.mitm ? 'Yes' : 'No'} / ${detail.rewritten ? 'Yes' : 'No'}`
                        }
                      />
                      {detail.error && (
                        <KeyValueRow label={isZh ? '错误信息' : 'Error'} value={detail.error} />
                      )}
                    </div>
                  )}
                  {detailTab === 'request' && (
                    <div className="code-block">
                      {detail.request_headers.map(([k, v]) => `${k}: ${v}`).join('\n')}
                      {detail.request_body ? `\n\n${detail.request_body}` : ''}
                    </div>
                  )}
                  {detailTab === 'response' && (
                    <div className="code-block">
                      {detail.response_headers.map(([k, v]) => `${k}: ${v}`).join('\n')}
                      {detail.response_body ? `\n\n${detail.response_body}` : ''}
                    </div>
                  )}
                  {detailTab === 'diff' && (
                    <div className="code-block">
                      {detail.rewrite_diff
                        ? JSON.stringify(detail.rewrite_diff, null, 2)
                        : isZh
                          ? '该请求未发生改写'
                          : 'No rewrite changes on this request'}
                    </div>
                  )}
                  {detailTab === 'frames' && (
                    <div
                      style={{
                        display: 'flex',
                        flexDirection: 'column',
                        gap: 6,
                        maxHeight: 400,
                        overflowY: 'auto',
                      }}
                    >
                      {frames.length === 0 ? (
                        <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                          {isZh ? '无数据帧记录' : 'No captured frames'}
                        </div>
                      ) : (
                        frames.map((f) => (
                          <div key={f.seq} className="code-block" style={{ padding: 8 }}>
                            <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                              #{f.seq} {f.direction} · {f.opcode || f.protocol_tag} · {formatBytes(f.length)}
                            </div>
                            <div>{f.text_preview ?? f.summary}</div>
                          </div>
                        ))
                      )}
                    </div>
                  )}
                </div>
              )}
            </Card>
          </div>
        </>
      )}

      {tab === 'mitm' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <Card>
            <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(240px, 1fr))', gap: 14 }}>
              <div>
                <div style={{ fontWeight: 600, marginBottom: 6 }}>
                  {isZh ? '需要解密的域名（每行一个）' : 'Decrypted Hosts (one per line)'}
                </div>
                <textarea
                  className="m-textarea mono"
                  value={hostsText}
                  onChange={(e) => setHostsText(e.target.value)}
                  placeholder="*.example.com"
                />
              </div>
              <div>
                <div style={{ fontWeight: 600, marginBottom: 6 }}>
                  {isZh ? '始终跳过解密的域名' : 'Excluded Hosts'}
                </div>
                <textarea
                  className="m-textarea mono"
                  value={excludedText}
                  onChange={(e) => setExcludedText(e.target.value)}
                  placeholder="pin.example.com"
                />
              </div>
            </div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 10 }}>
              <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                {isZh
                  ? `配置文件内置域名数：${hostsView?.static_hosts?.length ?? 0}`
                  : `Static hosts in profile: ${hostsView?.static_hosts?.length ?? 0}`}
              </span>
              <Button variant="primary" size="sm" onClick={() => void handleSaveHosts()}>
                {isZh ? '保存域名列表' : 'Save Hosts'}
              </Button>
            </div>
          </Card>

          <Card>
            <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
              <strong>
                {isZh
                  ? `动态改写规则（${mitmRules.length}）`
                  : `Dynamic Rewrite Rules (${mitmRules.length})`}
              </strong>
              <Button variant="outline" size="sm" onClick={() => setRuleModalOpen(true)}>
                <Plus size={13} />
                {isZh ? '新增改写规则' : 'Add Rewrite Rule'}
              </Button>
            </div>
            {mitmRules.length === 0 ? (
              <EmptyState title={isZh ? '暂无动态改写规则' : 'No dynamic rewrite rules'} />
            ) : (
              <div className="data-table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th style={{ width: 62 }}>{isZh ? '启用' : 'Active'}</th>
                      <th style={{ width: '18%' }}>{isZh ? '规则名称' : 'Name'}</th>
                      <th style={{ width: '20%' }}>{isZh ? '作用对象与动作' : 'Target / Action'}</th>
                      <th>{isZh ? '匹配表达式' : 'Pattern'}</th>
                      <th style={{ width: '20%' }}>{isZh ? '修改内容' : 'Replacement'}</th>
                      <th style={{ width: 50 }} />
                    </tr>
                  </thead>
                  <tbody>
                    {mitmRules.map((r) => (
                      <tr key={r.id}>
                        <td>
                          <Switch
                            checked={r.enabled}
                            ariaLabel={isZh ? `切换改写规则 ${r.name}` : `Toggle rewrite rule ${r.name}`}
                            onChange={async (enabled) => {
                              await caliboxApi.updateMitmRule(apiConfig, r.id, { enabled });
                              await loadMitm();
                            }}
                          />
                        </td>
                        <td style={{ fontWeight: 600 }}>{r.name}</td>
                        <td>
                          <Badge>
                            {r.kind || r.rule || '—'} / {r.action || '—'}
                          </Badge>
                        </td>
                        <td className="mono">{r.pattern || '—'}</td>
                        <td className="mono">
                          {r.target || ''} {r.value || ''}
                        </td>
                        <td style={{ textAlign: 'right' }}>
                          <Button
                            size="icon"
                            variant="ghost"
                            title={isZh ? '删除此改写规则' : 'Delete rewrite rule'}
                            aria-label={isZh ? '删除此改写规则' : 'Delete rewrite rule'}
                            onClick={() => setConfirmDeleteRule(r)}
                          >
                            <Trash2 size={14} />
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </Card>
        </div>
      )}

      {tab === 'ca' && (
        <Card>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 14 }}>
            <ShieldCheck size={20} color="var(--accent)" />
            <h3 style={{ margin: 0, fontSize: 15 }}>
              {isZh ? '解密根证书管理' : 'Root CA Certificate'}
            </h3>
            {caInfo && (
              <Badge tone={caInfo.ready ? 'success' : 'warning'}>
                {caInfo.ready ? (isZh ? '已生成' : 'Ready') : isZh ? '未生成' : 'Not Generated'}
              </Badge>
            )}
          </div>
          {caInfo ? (
            <>
              <KeyValueRow label={isZh ? '证书名称' : 'Common Name'} value={caInfo.common_name} />
              <KeyValueRow label={isZh ? '证书来源' : 'Source'} value={caInfo.source} />
              <KeyValueRow
                label={isZh ? '证书指纹' : 'Fingerprint'}
                value={<span className="mono">{caInfo.fingerprint || '—'}</span>}
              />
              <KeyValueRow
                label={isZh ? '生效日期' : 'Valid From'}
                value={caInfo.not_before ? formatDateYmd(new Date(caInfo.not_before)) : '—'}
              />
              <KeyValueRow
                label={isZh ? '到期日期' : 'Valid Until'}
                value={caInfo.not_after ? formatDateYmd(new Date(caInfo.not_after)) : '—'}
              />
            </>
          ) : (
            <EmptyState title={isZh ? '暂未读取到根证书信息' : 'CA certificate info unavailable'} />
          )}
          <div className="toolbar-row" style={{ marginTop: 14 }}>
            <Button variant="primary" onClick={() => void handleDownloadCa()}>
              <Download size={14} />
              {isZh ? '导出根证书文件' : 'Export CA Certificate'}
            </Button>
            <Button
              variant="danger"
              onClick={async () => {
                const updated = await caliboxApi.regenerateMitmCa(apiConfig);
                setCaInfo(updated);
                notify(isZh ? '已重新生成根证书' : 'Root CA regenerated', 'success');
              }}
            >
              <RefreshCw size={14} />
              {isZh ? '重新生成根证书' : 'Regenerate CA'}
            </Button>
          </div>
        </Card>
      )}

      {ruleModalOpen && (
        <Modal
          title={isZh ? '新增动态改写规则' : 'Add Rewrite Rule'}
          onClose={() => setRuleModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setRuleModalOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="primary"
                onClick={async () => {
                  try {
                    await caliboxApi.createMitmRule(apiConfig, {
                      ...ruleDraft,
                      name: ruleDraft.name.trim() || undefined,
                      enabled: true,
                      priority: 100,
                    });
                    setRuleModalOpen(false);
                    await loadMitm();
                  } catch (err) {
                    notify(err instanceof Error ? err.message : String(err), 'error');
                  }
                }}
              >
                {isZh ? '确认创建' : 'Create'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              className="m-input"
              placeholder={isZh ? '规则名称（可选）' : 'Rule name (optional)'}
              value={ruleDraft.name}
              onChange={(e) => setRuleDraft({ ...ruleDraft, name: e.target.value })}
            />
            <input
              className="m-input mono"
              placeholder={isZh ? '匹配网址正则表达式' : 'URL regex pattern'}
              value={ruleDraft.pattern}
              onChange={(e) => setRuleDraft({ ...ruleDraft, pattern: e.target.value })}
            />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <select
                aria-label={isZh ? '改写对象' : 'Rewrite target kind'}
                value={ruleDraft.kind}
                onChange={(e) => setRuleDraft({ ...ruleDraft, kind: e.target.value })}
              >
                <option value="request-header">{isZh ? '请求头' : 'Request Header'}</option>
                <option value="response-header">{isZh ? '响应头' : 'Response Header'}</option>
                <option value="url">{isZh ? '网址重定向或拦截' : 'URL Redirect / Reject'}</option>
                <option value="request-body">{isZh ? '请求正文' : 'Request Body'}</option>
                <option value="response-body">{isZh ? '响应正文' : 'Response Body'}</option>
              </select>
              <select
                aria-label={isZh ? '改写动作' : 'Rewrite action'}
                value={ruleDraft.action}
                onChange={(e) => setRuleDraft({ ...ruleDraft, action: e.target.value })}
              >
                <option value="add">{isZh ? '添加或设置' : 'Add / Set'}</option>
                <option value="replace">{isZh ? '替换内容' : 'Replace'}</option>
                <option value="del">{isZh ? '删除头部' : 'Remove Header'}</option>
                <option value="302">{isZh ? '302 临时重定向' : '302 Redirect'}</option>
                <option value="307">{isZh ? '307 重定向' : '307 Redirect'}</option>
                <option value="reject">{isZh ? '拦截并返回 403' : 'Reject (403)'}</option>
                <option value="reject-200">{isZh ? '拦截并返回空 200' : 'Reject Empty (200)'}</option>
                <option value="reject-dict">{isZh ? '拦截并返回空对象' : 'Reject JSON {}'}</option>
              </select>
            </div>
            <input
              className="m-input mono"
              placeholder={isZh ? '头部名称、重定向地址或待替换内容' : 'Header name, redirect URL, or match'}
              value={ruleDraft.target}
              onChange={(e) => setRuleDraft({ ...ruleDraft, target: e.target.value })}
            />
            <input
              className="m-input mono"
              placeholder={isZh ? '替换后的新值' : 'New value'}
              value={ruleDraft.value}
              onChange={(e) => setRuleDraft({ ...ruleDraft, value: e.target.value })}
            />
          </div>
        </Modal>
      )}

      {confirmClearOpen && (
        <Modal
          title={isZh ? '确认清空抓包记录' : 'Clear Captured Requests'}
          onClose={() => setConfirmClearOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmClearOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.clearCaptureRequests(apiConfig);
                  setRequests([]);
                  setDetail(null);
                  setSelectedId(null);
                  setConfirmClearOpen(false);
                }}
              >
                <Trash2 size={13} />
                {isZh ? '确认清空' : 'Clear'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? '清空后当前已录制的请求报文将无法恢复，是否继续？'
              : 'All currently captured HTTP requests and payloads will be permanently cleared.'}
          </p>
        </Modal>
      )}

      {confirmDeleteRule && (
        <Modal
          title={isZh ? '确认删除改写规则' : 'Delete Rewrite Rule'}
          onClose={() => setConfirmDeleteRule(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmDeleteRule(null)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.deleteMitmRule(apiConfig, confirmDeleteRule.id);
                  setConfirmDeleteRule(null);
                  await loadMitm();
                }}
              >
                <Trash2 size={13} />
                {isZh ? '删除' : 'Delete'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? `确定删除动态改写规则「${confirmDeleteRule.name}」吗？`
              : `Delete dynamic rewrite rule "${confirmDeleteRule.name}"?`}
          </p>
        </Modal>
      )}
    </div>
  );
}
