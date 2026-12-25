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
  const [inactiveMap, setInactiveMap] = useState<Record<number, string>>({});
  const [createOpen, setCreateOpen] = useState(false);
  const [newRuleText, setNewRuleText] = useState('');
  const [newRuleSlot, setNewRuleSlot] = useState('default');
  const [newRulePriority, setNewRulePriority] = useState('100');
  const [newRuleNote, setNewRuleNote] = useState('');
  const [confirmDeleteRule, setConfirmDeleteRule] = useState<DynamicRouteRule | null>(null);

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
      const nextSlots = res.slots ?? [];
      setSlots(nextSlots);
      setDynRules(res.rules ?? []);
      const reasons: Record<number, string> = {};
      for (const item of res.inactive ?? []) {
        reasons[item.id] = item.reason;
      }
      setInactiveMap(reasons);
      if (nextSlots.length > 0) {
        setNewRuleSlot((prev) => (nextSlots.includes(prev) ? prev : nextSlots[0]));
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    if (!isRunning) return;
    void loadActive();
    void loadDynamic();
  }, [isRunning, loadActive, loadDynamic]);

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
      await Promise.all([loadDynamic(), loadActive()]);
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
          <EmptyState
            icon={<Route size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后可查看当前生效规则与调试域名解析。' : 'Start the core in Overview to inspect rules and query DNS.'}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <Segmented
          value={tab}
          ariaLabel={isZh ? '规则视图切换' : 'Rules tab'}
          onChange={setTab}
          options={[
            {
              value: 'active',
              label: isZh ? `生效规则（${rules.length}）` : `Active (${rules.length})`,
            },
            {
              value: 'dynamic',
              label: isZh ? `动态规则（${dynRules.length}）` : `Dynamic (${dynRules.length})`,
            },
            { value: 'dns', label: isZh ? '域名解析测试' : 'DNS Query' },
          ]}
        />
        {tab === 'active' && (
          <div className="toolbar-row">
            <input
              className="m-input"
              data-search-input="true"
              style={{ width: 210 }}
              placeholder={isZh ? '搜索规则或目标…' : 'Filter rules...'}
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
            <Button
              size="icon"
              variant="outline"
              title={isZh ? '刷新规则' : 'Refresh rules'}
              aria-label={isZh ? '刷新规则' : 'Refresh rules'}
              onClick={() => void loadActive()}
            >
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
            <Button
              size="icon"
              variant="outline"
              title={isZh ? '刷新动态规则' : 'Refresh dynamic rules'}
              aria-label={isZh ? '刷新动态规则' : 'Refresh dynamic rules'}
              onClick={() => void loadDynamic()}
            >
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
                  <th style={{ width: '24%' }}>{isZh ? '规则类型' : 'Type'}</th>
                  <th style={{ width: '50%' }}>{isZh ? '匹配内容' : 'Payload'}</th>
                  <th style={{ width: '26%' }}>{isZh ? '目标出口' : 'Target'}</th>
                </tr>
              </thead>
              <tbody>
                {filteredRules.map((r, i) => (
                  <tr key={`${r.type}-${r.payload}-${i}`}>
                    <td>
                      <Badge>{r.type}</Badge>
                    </td>
                    <td className="mono" title={r.payload}>
                      {r.payload || '—'}
                    </td>
                    <td>
                      <Badge>{r.proxy}</Badge>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Card>
      )}

      {tab === 'dynamic' && (
        <Card>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', alignItems: 'center', marginBottom: 10 }}>
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '可用插入位置：' : 'Available slots:'}
            </span>
            {(slots.length > 0 ? slots : ['default']).map((s) => (
              <Badge key={s}>{s}</Badge>
            ))}
          </div>
          {dynRules.length === 0 ? (
            <EmptyState title={isZh ? '暂无动态路由规则' : 'No dynamic route rules'} />
          ) : (
            <div className="data-table-wrap">
              <table className="data-table">
                <thead>
                  <tr>
                    <th style={{ width: 62 }}>{isZh ? '启用' : 'Active'}</th>
                    <th style={{ width: '14%' }}>{isZh ? '位置' : 'Slot'}</th>
                    <th className="num" style={{ width: 76 }}>{isZh ? '优先级' : 'Priority'}</th>
                    <th>{isZh ? '规则内容' : 'Rule'}</th>
                    <th style={{ width: '18%' }}>{isZh ? '备注' : 'Note'}</th>
                    <th style={{ width: 52 }} />
                  </tr>
                </thead>
                <tbody>
                  {dynRules.map((r) => (
                    <tr key={r.id}>
                      <td>
                        <Switch
                          checked={r.enabled}
                          ariaLabel={isZh ? `切换规则 ${r.rule}` : `Toggle rule ${r.rule}`}
                          onChange={async (enabled) => {
                            await caliboxApi.updateRouteRule(apiConfig, r.id, { enabled });
                            await Promise.all([loadDynamic(), loadActive()]);
                          }}
                        />
                      </td>
                      <td>
                        <Badge>{r.slot}</Badge>
                      </td>
                      <td className="num">{r.priority}</td>
                      <td className="mono" title={r.rule}>
                        {r.rule}
                        {inactiveMap[r.id] && (
                          <div style={{ fontSize: 11, color: 'var(--warning)', marginTop: 2 }}>
                            {inactiveMap[r.id]}
                          </div>
                        )}
                      </td>
                      <td style={{ color: 'var(--text-muted)' }} title={r.note || ''}>
                        {r.note || '—'}
                      </td>
                      <td style={{ textAlign: 'right' }}>
                        <Button
                          size="icon"
                          variant="ghost"
                          title={isZh ? '删除此动态规则' : 'Delete dynamic rule'}
                          aria-label={isZh ? '删除此动态规则' : 'Delete dynamic rule'}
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
      )}

      {tab === 'dns' && (
        <Card>
          <div className="toolbar-row" style={{ marginBottom: 14 }}>
            <input
              className="m-input"
              style={{ flex: '1 1 220px', maxWidth: 380 }}
              value={dnsName}
              onChange={(e) => setDnsName(e.target.value)}
              placeholder="example.com"
            />
            <select
              aria-label={isZh ? '记录类型' : 'Record type'}
              value={dnsType}
              onChange={(e) => setDnsType(e.target.value)}
            >
              {['A', 'AAAA', 'CNAME', 'TXT', 'MX', 'HTTPS', 'SRV'].map((rt) => (
                <option key={rt} value={rt}>
                  {rt}
                </option>
              ))}
            </select>
            <Button variant="primary" onClick={() => void handleQueryDns()}>
              <Search size={13} />
              {isZh ? '查询解析' : 'Query'}
            </Button>
            <Button
              variant="outline"
              onClick={async () => {
                await caliboxApi.flushDns(apiConfig);
                notify(isZh ? '已清空解析缓存' : 'DNS cache flushed', 'success');
              }}
            >
              {isZh ? '清空解析缓存' : 'Flush DNS Cache'}
            </Button>
            <Button
              variant="outline"
              onClick={async () => {
                await caliboxApi.flushFakeIp(apiConfig);
                notify(isZh ? '已清空虚拟地址映射' : 'Fake-IP cache flushed', 'success');
              }}
            >
              {isZh ? '清空虚拟地址' : 'Flush Fake-IP'}
            </Button>
          </div>
          {dnsResp && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                <Badge tone={dnsResp.Status === 0 ? 'success' : 'danger'}>
                  {isZh ? `响应码：${dnsResp.Status}` : `Status: ${dnsResp.Status}`}
                </Badge>
                <Badge>
                  {isZh
                    ? `递归可用：${dnsResp.RA ? '是' : '否'}`
                    : `Recursive: ${dnsResp.RA ? 'Yes' : 'No'}`}
                </Badge>
                <Badge>
                  {isZh
                    ? `安全签名：${dnsResp.AD ? '已验证' : '无'}`
                    : `DNSSEC: ${dnsResp.AD ? 'Verified' : 'No'}`}
                </Badge>
              </div>
              {dnsResp.Answer?.length ? (
                <div className="data-table-wrap">
                  <table className="data-table">
                    <thead>
                      <tr>
                        <th style={{ width: '36%' }}>{isZh ? '查询域名' : 'Name'}</th>
                        <th className="num" style={{ width: '12%' }}>{isZh ? '记录类型' : 'Type'}</th>
                        <th className="num" style={{ width: '16%' }}>{isZh ? '有效期' : 'TTL'}</th>
                        <th>{isZh ? '解析结果' : 'Answer'}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {dnsResp.Answer.map((a, idx) => (
                        <tr key={idx}>
                          <td className="mono">{a.name}</td>
                          <td className="num">{a.type}</td>
                          <td className="num">
                            {a.TTL} {isZh ? '秒' : 's'}
                          </td>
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
              <Button variant="outline" onClick={() => setCreateOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button variant="primary" onClick={() => void handleCreateDyn()}>
                {isZh ? '确认添加' : 'Create'}
              </Button>
            </>
          }
        >
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            <input
              className="m-input mono"
              placeholder="DOMAIN-SUFFIX,example.com,DIRECT"
              value={newRuleText}
              onChange={(e) => setNewRuleText(e.target.value)}
            />
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <input
                className="m-input"
                placeholder={isZh ? '插入位置' : 'Slot'}
                value={newRuleSlot}
                onChange={(e) => setNewRuleSlot(e.target.value)}
                list="route-slots-list"
              />
              <datalist id="route-slots-list">
                {slots.map((s) => (
                  <option key={s} value={s} />
                ))}
              </datalist>
              <input
                className="m-input"
                type="number"
                placeholder={isZh ? '优先级（数字越小越靠前）' : 'Priority'}
                value={newRulePriority}
                onChange={(e) => setNewRulePriority(e.target.value)}
              />
            </div>
            <input
              className="m-input"
              placeholder={isZh ? '备注说明（可选）' : 'Note (optional)'}
              value={newRuleNote}
              onChange={(e) => setNewRuleNote(e.target.value)}
            />
          </div>
        </Modal>
      )}

      {confirmDeleteRule && (
        <Modal
          title={isZh ? '确认删除动态规则' : 'Delete Dynamic Rule'}
          onClose={() => setConfirmDeleteRule(null)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmDeleteRule(null)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.deleteRouteRule(apiConfig, confirmDeleteRule.id);
                  setConfirmDeleteRule(null);
                  await Promise.all([loadDynamic(), loadActive()]);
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
              ? `确定删除动态路由规则「${confirmDeleteRule.rule}」吗？`
              : `Delete dynamic route rule "${confirmDeleteRule.rule}"?`}
          </p>
        </Modal>
      )}
    </div>
  );
}
