import { useAtomValue } from 'jotai';
import { Plus, Trash2 } from 'lucide-react';
import { type FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore, useRefresh } from '~/app/useCore';
import { RuleDialog } from '~/components/RuleDialog';
import { Button, CoreStopped, Empty, Page, SearchBox, Switch, Tabs, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { DnsQueryResponse, RouteRulesView, RuleItem } from '~/types/calibox';

const DNS_TYPES = ['A', 'AAAA', 'CNAME', 'TXT', 'MX', 'HTTPS', 'SRV'];
const DNS_NAMES: Record<number, string> = { 1: 'A', 2: 'NS', 5: 'CNAME', 6: 'SOA', 15: 'MX', 16: 'TXT', 28: 'AAAA', 33: 'SRV', 65: 'HTTPS' };

function DnsTest() {
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [name, setName] = useState('');
  const [type, setType] = useState('A');
  const [answer, setAnswer] = useState<DnsQueryResponse | null>(null);
  const query = async (e: FormEvent) => {
    e.preventDefault();
    setAnswer((await attempt(() => caliboxApi.queryDns(api, name.trim(), type))) ?? null);
  };
  const records = [...(answer?.Answer ?? []), ...(answer?.Authority ?? [])];
  return (
    <div className="narrow stack">
      <form className="row wrap" onSubmit={(e) => void query(e)}>
        <input
          className="input grow"
          data-search-input="true"
          placeholder="example.com"
          aria-label={tr('域名', 'Domain')}
          value={name}
          onChange={(e) => setName(e.target.value)}
        />
        <select className="select" aria-label={tr('记录类型', 'Record type')} value={type} onChange={(e) => setType(e.target.value)}>
          {DNS_TYPES.map((t) => (
            <option key={t}>{t}</option>
          ))}
        </select>
        <Button kind="primary" type="submit" disabled={!name.trim()}>
          {tr('查询', 'Look up')}
        </Button>
      </form>
      <div className="row">
        <Button small onClick={() => void attempt(() => caliboxApi.flushDns(api), tr('DNS 缓存已清空', 'DNS cache cleared'))}>
          {tr('清空 DNS 缓存', 'Clear DNS cache')}
        </Button>
        <Button small onClick={() => void attempt(() => caliboxApi.flushFakeIp(api), tr('Fake-IP 已清空', 'Fake-IP cleared'))}>
          {tr('清空 Fake-IP', 'Clear Fake-IP')}
        </Button>
      </div>
      {answer && (
        <>
          <p className="muted">
            {answer.Status === 0
              ? tr(`查询成功，${records.length} 条记录`, `Success, ${records.length} record(s)`)
              : tr(`查询失败，响应码 ${answer.Status}`, `Failed, response code ${answer.Status}`)}
            {answer.AD && tr('，DNSSEC 已验证', ', DNSSEC verified')}
          </p>
          {records.length > 0 && (
            <table className="table selectable">
              <thead>
                <tr>
                  <th>{tr('名称', 'Name')}</th>
                  <th style={{ width: 80 }}>{tr('类型', 'Type')}</th>
                  <th style={{ width: 80 }}>TTL</th>
                  <th>{tr('结果', 'Data')}</th>
                </tr>
              </thead>
              <tbody>
                {records.map((r, i) => (
                  <tr key={i}>
                    <td title={r.name}>{r.name}</td>
                    <td>{DNS_NAMES[r.type] ?? r.type}</td>
                    <td className="num">{r.TTL}</td>
                    <td title={r.data}>{r.data}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </div>
  );
}

export function RulesPage() {
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const [tab, setTab] = useState<'active' | 'mine' | 'dns'>('active');
  const [rules, setRules] = useState<RuleItem[]>([]);
  const [mine, setMine] = useState<RouteRulesView>({ slots: [], rules: [] });
  const [search, setSearch] = useState('');
  const [adding, setAdding] = useState(false);

  const load = useCallback(async () => {
    if (!running) return;
    await attempt(async () => {
      const [a, b] = await Promise.all([caliboxApi.getRules(api), caliboxApi.getRouteRules(api)]);
      setRules(a.rules ?? []);
      setMine(b);
    });
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    return q ? rules.filter((r) => `${r.type}\n${r.payload}\n${r.proxy}`.toLowerCase().includes(q)) : rules;
  }, [rules, search]);

  const title = tr('规则', 'Rules');
  if (!running) return <CoreStopped title={title} />;

  const change = async (action: () => Promise<unknown>) => {
    await attempt(action);
    await load();
  };
  const list = mine.rules ?? [];
  const reason = (id: number) => mine.inactive?.find((i) => i.id === id)?.reason;

  return (
    <Page
      fill
      title={title}
      tools={
        tab === 'active' ? (
          <SearchBox value={search} placeholder={tr('搜索规则', 'Search rules')} onChange={setSearch} />
        ) : (
          tab === 'mine' && (
            <Button kind="primary" onClick={() => setAdding(true)}>
              <Plus size={15} />
              {tr('添加规则', 'Add rule')}
            </Button>
          )
        )
      }
    >
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'active', label: tr(`全部规则 ${rules.length}`, `All rules ${rules.length}`) },
          { value: 'mine', label: tr(`我加的 ${list.length}`, `Added by me ${list.length}`) },
          { value: 'dns', label: tr('DNS 查询', 'DNS lookup') },
        ]}
      />
      {tab === 'dns' && <DnsTest />}
      {tab === 'active' &&
        (shown.length === 0 ? (
          <Empty title={tr('没有符合条件的规则', 'No matching rule')} />
        ) : (
          <div className="scroll">
            <table className="table">
              <thead>
                <tr>
                  <th style={{ width: 170 }}>{tr('类型', 'Type')}</th>
                  <th>{tr('内容', 'Value')}</th>
                  <th style={{ width: '28%' }}>{tr('出口', 'Target')}</th>
                </tr>
              </thead>
              <tbody>
                {shown.slice(0, 500).map((r, i) => (
                  <tr key={i}>
                    <td className="muted">{r.type}</td>
                    <td title={r.payload}>{r.payload || '—'}</td>
                    <td title={r.proxy}>{r.proxy}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            {shown.length > 500 && (
              <p className="muted" style={{ padding: '12px 0' }}>
                {tr(`只显示前 500 条，共 ${shown.length} 条，请用搜索查找。`, `Showing 500 of ${shown.length}. Search to find the rest.`)}
              </p>
            )}
          </div>
        ))}
      {tab === 'mine' &&
        (list.length === 0 ? (
          <Empty
            title={tr('还没有自己加的规则', 'No rules of your own')}
            hint={tr('加了立即生效，不用改配置文件。', 'Rules you add apply at once, without editing the profile.')}
          />
        ) : (
          <div className="scroll">
            <table className="table">
              <thead>
                <tr>
                  <th style={{ width: 54 }}>{tr('启用', 'On')}</th>
                  <th>{tr('规则', 'Rule')}</th>
                  <th style={{ width: 110 }}>{tr('位置', 'Slot')}</th>
                  <th style={{ width: 70 }}>{tr('优先级', 'Priority')}</th>
                  <th style={{ width: '20%' }}>{tr('备注', 'Note')}</th>
                  <th style={{ width: 44 }} />
                </tr>
              </thead>
              <tbody>
                {list.map((r) => (
                  <tr key={r.id}>
                    <td>
                      <Switch
                        checked={r.enabled}
                        label={tr(`启用 ${r.rule}`, `Enable ${r.rule}`)}
                        onChange={(enabled) => void change(() => caliboxApi.updateRouteRule(api, r.id, { enabled }))}
                      />
                    </td>
                    <td title={reason(r.id) ?? r.rule}>
                      {r.rule}
                      {reason(r.id) && <small style={{ color: 'var(--warning)' }}>{reason(r.id)}</small>}
                    </td>
                    <td>
                      <Tag>{r.slot}</Tag>
                    </td>
                    <td className="num">{r.priority}</td>
                    <td className="muted" title={r.note ?? ''}>
                      {r.note}
                    </td>
                    <td className="right">
                      <Button
                        kind="quiet"
                        small
                        icon={tr('删除', 'Delete')}
                        onClick={() =>
                          askConfirm({
                            title: tr('删除这条规则？', 'Delete this rule?'),
                            body: r.rule,
                            action: tr('删除', 'Delete'),
                            run: () => change(() => caliboxApi.deleteRouteRule(api, r.id)),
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
          </div>
        ))}
      {adding && <RuleDialog onClose={() => setAdding(false)} onDone={() => void load()} />}
    </Page>
  );
}
