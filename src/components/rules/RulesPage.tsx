import { useAtomValue } from 'jotai';
import { Plus, RefreshCw, Route, Search, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState, Modal, Segmented, Switch } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { DnsQueryResponse, DynamicRouteRule, RuleItem } from '~/types/calibox';

type SubTab = 'active' | 'dynamic' | 'dns';

export function RulesPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [tab, setTab] = useState<SubTab>('active');
  const [rules, setRules] = useState<RuleItem[]>([]);
  const [search, setSearch] = useState('');

  const [slots, setSlots] = useState<string[]>([]);
  const [dynRules, setDynRules] = useState<DynamicRouteRule[]>([]);
  const [createOpen, setCreateOpen] = useState(false);
  const [newRuleText, setNewRuleText] = useState('');
  const [newRuleSlot, setNewRuleSlot] = useState('default');
  const [newRulePriority, setNewRulePriority] = useState('100');
  const [newRuleNote, setNewRuleNote] = useState('');

  const [dnsName, setDnsName] = useState('example.com');
  const [dnsType, setDnsType] = useState('A');
  const [dnsResp, setDnsResp] = useState<DnsQueryResponse | null>(null);

  const loadActive = useCallback(async () => {
    if (!isRunning) return;
    try {
      const res = await caliboxApi.getRules(apiConfig);
      setRules(res.rules ?? []);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  const loadDynamic = useCallback(async () => {
    if (!isRunning) return;
    try {
      const res = await caliboxApi.getRouteRules(apiConfig);
      setSlots(res.slots ?? []);
      setDynRules(res.rules ?? []);
      if (res.slots?.length && !res.slots.includes(newRuleSlot)) {
        setNewRuleSlot(res.slots[0]);
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning, newRuleSlot]);

  useEffect(() => {
    if (tab === 'active') void loadActive();
    else if (tab === 'dynamic') void loadDynamic();
  }, [tab, loadActive, loadDynamic]);

  const filteredRules = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return rules.slice(0, 500);
    return rules
      .filter(
        (r) =>
          r.type.toLowerCase().includes(q) ||
          r.payload.toLowerCase().includes(q) ||
          r.proxy.toLowerCase().includes(q),
      )
      .slice(0, 500);
  }, [rules, search]);

  const handleCreateDyn = async () => {
    try {
      await caliboxApi.createRouteRule(apiConfig, {
        rule: newRuleText.trim(),
        slot: newRuleSlot,
        priority: Number.parseInt(newRulePriority, 10) || 100,
        note: newRuleNote.trim() || undefined,
        enabled: true,
      });
      setCreateOpen(false);
      setNewRuleText('');
      setNewRuleNote('');
      await loadDynamic();
      notify(isZh ? '动态规则已添加' : 'Dynamic rule added', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleQueryDns = async () => {
    try {
      setDnsResp(await caliboxApi.queryDns(apiConfig, dnsName, dnsType));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState icon={<Route size={32} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <Segmented
          value={tab}
          onChange={setTab}
          options={[
            { value: 'active', label: isZh ? `生效规则 (${rules.length})` : `Active (${rules.length})` },
            { value: 'dynamic', label: isZh ? `动态规则 (${dynRules.length})` : `Dynamic (${dynRules.length})` },
            { value: 'dns', label: isZh ? 'DNS 调试' : 'DNS Query' },
          ]}
        />
        {tab === 'active' && (
          <div className="toolbar-row">
            <input className="m-input" data-search-input="true" style={{ width: 220 }} placeholder={isZh ? '搜索规则...' : 'Filter rules...'} value={search} onChange={(e) => setSearch(e.target.value)} />
            <Button size="icon" variant="outline" onClick={() => void loadActive()}>
              <RefreshCw size={14} />
            </Button>
          </div>
        )}
        {tab === 'dynamic' && (
          <div className="toolbar-row">
            <Button variant="primary" size="sm" onClick={() => setCreateOpen(true)}>
              <Plus size={13} />
              {isZh ? '新增动态规则' : 'Add Dynamic Rule'}
            </Button>
            <Button size="icon" variant="outline" onClick={() => void loadDynamic()}>
              <RefreshCw size={14} />
            </Button>
          </div>
        )}
      </div>

      {tab === 'active' && (
        <Card>
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{isZh ? '类型' : 'Type'}</th>
                  <th>{isZh ? '匹配内容' : 'Payload'}</th>
                  <th>{isZh ? '目标出站' : 'Target'}</th>
                </tr>
              </thead>
              <tbody>
                {filteredRules.map((r, i) => (
                  <tr key={`${r.type}-${r.payload}-${i}`}>
                    <td><Badge>{r.type}</Badge></td>
                    <td className="mono">{r.payload}</td>
                    <td><Badge tone="accent">{r.proxy}</Badge></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      )}

      {tab === 'dynamic' && (
        <Card>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 10 }}>
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>SLOTs:</span>
            {slots.length > 0 ? slots.map((s) => <Badge key={s} tone="accent">{s}</Badge>) : <Badge>default</Badge>}
          </div>
          {dynRules.length === 0 ? (
            <EmptyState title={isZh ? '暂无动态路由规则' : 'No dynamic route rules'} />
          ) : (
            <div className="data-table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th>{isZh ? '启用' : 'On'}</th>
                    <th>Slot</th>
                    <th>{isZh ? '优先级' : 'Prio'}</th>
                    <th>{isZh ? '规则' : 'Rule'}</th>
                    <th>{isZh ? '备注' : 'Note'}</th>
                    <th />
                  </tr>
                </thead>
                <tbody>
                  {dynRules.map((r) => (
                    <tr key={r.id}>
                      <td>
                        <Switch
                          checked={r.enabled}
                          onChange={async (enabled) => {
                            await caliboxApi.updateRouteRule(apiConfig, r.id, { enabled });
                            await loadDynamic();
                          }}
                        />
                      </td>
                      <td><Badge>{r.slot}</Badge></td>
                      <td className="tabular">{r.priority}</td>
                      <td className="mono">{r.rule}</td>
                      <td style={{ color: 'var(--text-muted)' }}>{r.note || '-'}</td>
                      <td style={{ textAlign: 'right' }}>
                        <Button
                          size="sm"
                          variant="danger"
                          onClick={async () => {
                            await caliboxApi.deleteRouteRule(apiConfig, r.id);
                            await loadDynamic();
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
      )}

      {tab === 'dns' && (
        <Card>
          <div className="toolbar-row" style={{ marginBottom: 14 }}>
            <input className="m-input" style={{ flex: '1 1 260px', maxWidth: 420 }} value={dnsName} onChange={(e) => setDnsName(e.target.value)} placeholder="example.com" />
            <select value={dnsType} onChange={(e) => setDnsType(e.target.value)}>
              {['A', 'AAAA', 'CNAME', 'TXT', 'MX', 'HTTPS', 'SRV'].map((t) => (
                <option key={t} value={t}>{t}</option>
              ))}
            </select>
            <Button variant="primary" onClick={() => void handleQueryDns()}>
              <Search size={13} />
              {isZh ? '查询' : 'Query'}
            </Button>
            <Button variant="outline" onClick={async () => { await caliboxApi.flushDns(apiConfig); notify(isZh ? '已刷新 DNS 缓存' : 'DNS cache flushed', 'success'); }}>
              {isZh ? '清 DNS 缓存' : 'Flush DNS'}
            </Button>
            <Button variant="outline" onClick={async () => { await caliboxApi.flushFakeIp(apiConfig); notify(isZh ? '已刷新 Fake-IP' : 'Fake-IP flushed', 'success'); }}>
              {isZh ? '清 Fake-IP' : 'Flush Fake-IP'}
            </Button>
          </div>
          {dnsResp && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'flex', gap: 6 }}>
                <Badge tone={dnsResp.Status === 0 ? 'success' : 'danger'}>Status: {dnsResp.Status}</Badge>
                <Badge>RA: {String(dnsResp.RA)}</Badge>
                <Badge>AD: {String(dnsResp.AD)}</Badge>
              </div>
              {dnsResp.Answer?.length ? (
                <div className="data-table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr><th>Name</th><th>Type</th><th>TTL</th><th>Data</th></tr>
                    </thead>
                    <tbody>
                      {dnsResp.Answer.map((a, idx) => (
                        <tr key={idx}>
                          <td className="mono">{a.name}</td>
                          <td>{a.type}</td>
                          <td className="tabular">{a.TTL}s</td>
                          <td className="mono">{a.data}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              ) : (
                <div className="code-block">{JSON.stringify(dnsResp, null, 2)}</div>
              )}
            </div>
          )}
        </Card>
      )}

      {createOpen && (
        <Modal
          title={isZh ? '新增动态路由规则' : 'Create Dynamic Route Rule'}
          onClose={() => setCreateOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setCreateOpen(false)}>{isZh ? '取消' : 'Cancel'}</Button>
              <Button variant="primary" onClick={() => void handleCreateDyn()}>{isZh ? '添加' : 'Create'}</Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input className="m-input mono" placeholder="DOMAIN-SUFFIX,example.com,DIRECT" value={newRuleText} onChange={(e) => setNewRuleText(e.target.value)} />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <input className="m-input" placeholder="Slot" value={newRuleSlot} onChange={(e) => setNewRuleSlot(e.target.value)} list="route-slots-list" />
              <datalist id="route-slots-list">
                {slots.map((s) => <option key={s} value={s} />)}
              </datalist>
              <input className="m-input" type="number" placeholder="Priority" value={newRulePriority} onChange={(e) => setNewRulePriority(e.target.value)} />
            </div>
            <input className="m-input" placeholder={isZh ? '备注（可选）' : 'Note (optional)'} value={newRuleNote} onChange={(e) => setNewRuleNote(e.target.value)} />
          </div>
        </Modal>
      )}
    </div>
  );
}
