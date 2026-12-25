import { useAtomValue, useSetAtom } from 'jotai';
import { Download, Plus, Radar, RefreshCw, ShieldCheck, Trash2 } from 'lucide-react';
import { save } from '@tauri-apps/plugin-dialog';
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
import { formatBytes } from '~/utils/format';

type SubTab = 'requests' | 'mitm' | 'ca';
type DetailTab = 'overview' | 'request' | 'response' | 'diff' | 'frames';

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
  const [ruleDraft, setRuleDraft] = useState({ name: '', kind: 'rewrite_header', pattern: '', action: 'set', target: '', value: '' });

  const [caInfo, setCaInfo] = useState<CaInfo | null>(null);

  const loadStatus = useCallback(async () => {
    if (!isRunning) return;
    try {
      const st = await caliboxApi.getCaptureStatus(apiConfig);
      setStatus(st);
      setCaptureActive(Boolean(st.capture_enabled || st.mitm_enabled));
    } catch {
      // Optional endpoint on older builds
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
      const hosts = hostsText.split('\n').map((s) => s.trim()).filter(Boolean);
      const excluded_hosts = excludedText.split('\n').map((s) => s.trim()).filter(Boolean);
      const updated = await caliboxApi.putMitmHosts(apiConfig, { hosts, excluded_hosts });
      setHostsView(updated);
      notify(isZh ? 'MITM 域名配置已更新' : 'MITM hosts updated', 'success');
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
        notify(isZh ? 'CA 证书已导出' : 'CA certificate saved', 'success');
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState icon={<Radar size={32} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <Card>
        <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
          <div className="toolbar-row" style={{ gap: 16 }}>
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600 }}>
              <Switch
                checked={Boolean(status?.capture_enabled)}
                onChange={(v) => void toggleStatus({ capture_enabled: v })}
              />
              {isZh ? '抓包 Capture' : 'Capture'}
            </label>
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 600 }}>
              <Switch
                checked={Boolean(status?.mitm_enabled)}
                onChange={(v) => void toggleStatus({ mitm_enabled: v })}
              />
              MITM
            </label>
            {status && (
              <Badge tone="accent">
                {status.captured_count} / {status.max_entries}
              </Badge>
            )}
          </div>
          <Segmented
            value={tab}
            onChange={setTab}
            options={[
              { value: 'requests', label: isZh ? '抓包记录' : 'Requests' },
              { value: 'mitm', label: isZh ? 'MITM 域名与重写' : 'Hosts & Rules' },
              { value: 'ca', label: isZh ? 'CA 证书' : 'CA Cert' },
            ]}
          />
        </div>
      </Card>

      {tab === 'requests' && (
        <>
          <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
            <div className="toolbar-row">
              <input className="m-input" data-search-input="true" style={{ width: 240 }} placeholder={isZh ? '搜索 URL / Host...' : 'Search URL / Host...'} value={query} onChange={(e) => setQuery(e.target.value)} />
              <select value={methodFilter} onChange={(e) => setMethodFilter(e.target.value)}>
                <option value="">{isZh ? '全部方法' : 'All Methods'}</option>
                {['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'CONNECT'].map((m) => (
                  <option key={m} value={m}>{m}</option>
                ))}
              </select>
              <Button size="sm" variant={mitmOnly ? 'tonal' : 'outline'} onClick={() => setMitmOnly((v) => !v)}>
                MITM Only
              </Button>
              <Button size="icon" variant="outline" onClick={() => void loadRequests()}>
                <RefreshCw size={14} />
              </Button>
            </div>
            <Button
              size="sm"
              variant="danger"
              onClick={async () => {
                await caliboxApi.clearCaptureRequests(apiConfig);
                setRequests([]);
                setDetail(null);
                setSelectedId(null);
              }}
            >
              <Trash2 size={13} />
              {isZh ? '清空' : 'Clear'}
            </Button>
          </div>

          <div className="capture-split">
            <Card style={{ padding: 10 }}>
              {requests.length === 0 ? (
                <EmptyState title={isZh ? '暂无抓包记录' : 'No captured requests'} />
              ) : (
                <div className="data-table-wrap" style={{ maxHeight: 560, overflowY: 'auto' }}>
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th>Method</th>
                        <th>Status</th>
                        <th>URL</th>
                        <th>Time</th>
                      </tr>
                    </thead>
                    <tbody>
                      {requests.map((r) => (
                        <tr
                          key={r.id}
                          style={{
                            cursor: 'pointer',
                            background: selectedId === r.id ? 'var(--accent-soft)' : undefined,
                          }}
                          onClick={() => void openDetail(r.id)}
                        >
                          <td>
                            <Badge tone={r.rewritten ? 'warning' : 'default'}>{r.method}</Badge>
                          </td>
                          <td>
                            <Badge tone={r.status >= 400 ? 'danger' : r.status >= 200 && r.status < 300 ? 'success' : 'default'}>
                              {r.status || '-'}
                            </Badge>
                          </td>
                          <td className="mono" style={{ maxWidth: 280, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                            {r.host}{r.url}
                          </td>
                          <td className="tabular" style={{ whiteSpace: 'nowrap' }}>{r.duration_ms}ms</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </Card>

            <Card>
              {!detail ? (
                <EmptyState title={isZh ? '选择一条请求查看详情' : 'Select a request to inspect'} />
              ) : (
                <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                  <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
                    <Segmented
                      value={detailTab}
                      onChange={setDetailTab}
                      options={[
                        { value: 'overview', label: isZh ? '概览' : 'Info' },
                        { value: 'request', label: 'Req' },
                        { value: 'response', label: 'Res' },
                        { value: 'diff', label: 'Diff' },
                        { value: 'frames', label: `WS (${frames.length})` },
                      ]}
                    />
                  </div>
                  {detailTab === 'overview' && (
                    <div>
                      <KeyValueRow label="URL" value={`${detail.scheme}://${detail.host}${detail.url}`} />
                      <KeyValueRow label="Method / Status" value={`${detail.method} / ${detail.status}`} />
                      <KeyValueRow label="Duration" value={`${detail.duration_ms} ms`} />
                      <KeyValueRow label="Req / Res Size" value={`${formatBytes(detail.request_size)} / ${formatBytes(detail.response_size)}`} />
                      <KeyValueRow label="MITM / Rewritten" value={`${detail.mitm ? 'Yes' : 'No'} / ${detail.rewritten ? 'Yes' : 'No'}`} />
                      {detail.error && <KeyValueRow label="Error" value={detail.error} />}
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
                      {detail.rewrite_diff ? JSON.stringify(detail.rewrite_diff, null, 2) : (isZh ? '无重写差异' : 'No rewrite diff')}
                    </div>
                  )}
                  {detailTab === 'frames' && (
                    <div style={{ display: 'flex', flexDirection: 'column', gap: 6, maxHeight: 400, overflowY: 'auto' }}>
                      {frames.length === 0 ? (
                        <div style={{ fontSize: 12, color: 'var(--text-muted)' }}>{isZh ? '无帧记录' : 'No frames'}</div>
                      ) : frames.map((f) => (
                        <div key={f.seq} className="code-block" style={{ padding: 8 }}>
                          <div style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                            #{f.seq} {f.direction} · {f.opcode || f.protocol_tag} · {f.length}B
                          </div>
                          <div>{f.text_preview ?? f.summary}</div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              )}
            </Card>
          </div>
        </>
      )}

      {tab === 'mitm' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Card>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 14 }}>
              <div>
                <div style={{ fontWeight: 600, marginBottom: 6 }}>{isZh ? '动态解密域名 (Hosts)' : 'Dynamic MITM Hosts'}</div>
                <textarea className="m-textarea mono" value={hostsText} onChange={(e) => setHostsText(e.target.value)} placeholder="*.example.com" />
              </div>
              <div>
                <div style={{ fontWeight: 600, marginBottom: 6 }}>{isZh ? '排除域名 (Excluded)' : 'Excluded Hosts'}</div>
                <textarea className="m-textarea mono" value={excludedText} onChange={(e) => setExcludedText(e.target.value)} placeholder="api.bank.com" />
              </div>
            </div>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 10 }}>
              <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
                {isZh ? `静态配置域名: ${hostsView?.static_hosts?.length ?? 0}` : `Static hosts: ${hostsView?.static_hosts?.length ?? 0}`}
              </span>
              <Button variant="primary" size="sm" onClick={() => void handleSaveHosts()}>
                {isZh ? '保存域名配置' : 'Save Hosts'}
              </Button>
            </div>
          </Card>

          <Card>
            <div className="toolbar-row" style={{ justifyContent: 'space-between', marginBottom: 10 }}>
              <strong>{isZh ? `动态重写规则 (${mitmRules.length})` : `Rewrite Rules (${mitmRules.length})`}</strong>
              <Button variant="primary" size="sm" onClick={() => setRuleModalOpen(true)}>
                <Plus size={13} />
                {isZh ? '新增规则' : 'Add Rule'}
              </Button>
            </div>
            {mitmRules.length === 0 ? (
              <EmptyState title={isZh ? '暂无 MITM 重写规则' : 'No MITM rewrite rules'} />
            ) : (
              <div className="data-table-wrap">
                <table className="data-table">
                  <thead>
                    <tr>
                      <th>On</th>
                      <th>Name</th>
                      <th>Kind / Action</th>
                      <th>Pattern</th>
                      <th>Target / Value</th>
                      <th />
                    </tr>
                  </thead>
                  <tbody>
                    {mitmRules.map((r) => (
                      <tr key={r.id}>
                        <td>
                          <Switch
                            checked={r.enabled}
                            onChange={async (enabled) => {
                              await caliboxApi.updateMitmRule(apiConfig, r.id, { enabled });
                              await loadMitm();
                            }}
                          />
                        </td>
                        <td style={{ fontWeight: 600 }}>{r.name}</td>
                        <td><Badge>{r.kind || r.rule || '-'} / {r.action || '-'}</Badge></td>
                        <td className="mono">{r.pattern || '-'}</td>
                        <td className="mono">{r.target || ''} {r.value || ''}</td>
                        <td style={{ textAlign: 'right' }}>
                          <Button
                            size="sm"
                            variant="danger"
                            onClick={async () => {
                              await caliboxApi.deleteMitmRule(apiConfig, r.id);
                              await loadMitm();
                            }}
                          >
                            <Trash2 size={12} />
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
            <ShieldCheck size={22} color="var(--accent)" />
            <h3 style={{ margin: 0 }}>{isZh ? 'MITM 根证书管理' : 'MITM Root CA'}</h3>
            {caInfo && <Badge tone={caInfo.ready ? 'success' : 'warning'}>{caInfo.ready ? 'Ready' : 'Not Ready'}</Badge>}
          </div>
          {caInfo ? (
            <>
              <KeyValueRow label="Common Name" value={caInfo.common_name} />
              <KeyValueRow label="Source" value={caInfo.source} />
              <KeyValueRow label="Fingerprint" value={<span className="mono">{caInfo.fingerprint || '-'}</span>} />
              <KeyValueRow label="Not Before" value={caInfo.not_before || '-'} />
              <KeyValueRow label="Not After" value={caInfo.not_after || '-'} />
            </>
          ) : (
            <EmptyState title={isZh ? '无法读取证书信息' : 'CA info unavailable'} />
          )}
          <div className="toolbar-row" style={{ marginTop: 14 }}>
            <Button variant="primary" onClick={() => void handleDownloadCa()}>
              <Download size={14} />
              {isZh ? '导出 calibox-mitm-ca.crt' : 'Export CA Certificate'}
            </Button>
            <Button
              variant="danger"
              onClick={async () => {
                const updated = await caliboxApi.regenerateMitmCa(apiConfig);
                setCaInfo(updated);
                notify(isZh ? '已重新生成 CA 证书' : 'CA regenerated', 'success');
              }}
            >
              <RefreshCw size={14} />
              {isZh ? '重新生成 CA' : 'Regenerate CA'}
            </Button>
          </div>
        </Card>
      )}

      {ruleModalOpen && (
        <Modal
          title={isZh ? '新增 MITM 重写规则' : 'Add MITM Rewrite Rule'}
          onClose={() => setRuleModalOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setRuleModalOpen(false)}>{isZh ? '取消' : 'Cancel'}</Button>
              <Button
                variant="primary"
                onClick={async () => {
                  try {
                    await caliboxApi.createMitmRule(apiConfig, { ...ruleDraft, enabled: true, priority: 100 });
                    setRuleModalOpen(false);
                    await loadMitm();
                  } catch (err) {
                    notify(err instanceof Error ? err.message : String(err), 'error');
                  }
                }}
              >
                {isZh ? '创建' : 'Create'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input className="m-input" placeholder="Name" value={ruleDraft.name} onChange={(e) => setRuleDraft({ ...ruleDraft, name: e.target.value })} />
            <input className="m-input mono" placeholder="Pattern (regex/URL)" value={ruleDraft.pattern} onChange={(e) => setRuleDraft({ ...ruleDraft, pattern: e.target.value })} />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <input className="m-input" placeholder="Kind (e.g. rewrite_header)" value={ruleDraft.kind} onChange={(e) => setRuleDraft({ ...ruleDraft, kind: e.target.value })} />
              <input className="m-input" placeholder="Action (set/remove/replace)" value={ruleDraft.action} onChange={(e) => setRuleDraft({ ...ruleDraft, action: e.target.value })} />
            </div>
            <input className="m-input mono" placeholder="Target (header/match)" value={ruleDraft.target} onChange={(e) => setRuleDraft({ ...ruleDraft, target: e.target.value })} />
            <input className="m-input mono" placeholder="Value" value={ruleDraft.value} onChange={(e) => setRuleDraft({ ...ruleDraft, value: e.target.value })} />
          </div>
        </Modal>
      )}
    </div>
  );
}
