import { useAtomValue } from 'jotai';
import { Plus, Route, Search, Trash2, UserPen } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { type FormEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore, useRefresh } from '~/app/useCore';
import { RuleDialog } from '~/components/RuleDialog';
import { Button, CoreStopped, Empty, Loading, LoadFailed, Page, SearchBox, Select, Switch, TabPanel, Tabs, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt, notify } from '~/store/app';
import type { DnsQueryResponse, RouteRulesView, RuleItem } from '~/types/calibox';

const DNS_TYPES = ['A', 'AAAA', 'CNAME', 'TXT', 'MX', 'HTTPS', 'SRV'];
const DNS_NAMES: Record<number, string> = { 1: 'A', 2: 'NS', 5: 'CNAME', 6: 'SOA', 15: 'MX', 16: 'TXT', 28: 'AAAA', 33: 'SRV', 65: 'HTTPS' };

function DnsTest() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [name, setName] = useState('');
  const [type, setType] = useState('A');
  const [busy, setBusy] = useState(false);
  const [answer, setAnswer] = useState<DnsQueryResponse | null>(null);
  const query = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setAnswer((await attempt(() => caliboxApi.queryDns(api, name.trim(), type))) ?? null);
    setBusy(false);
  };
  const records = [...(answer?.Answer ?? []), ...(answer?.Authority ?? [])];
  return (
    <div className="narrow stack">
      <form className="row wrap" onSubmit={(e) => void query(e)}>
        <input
          className="input grow"
          data-search-input="true"
          placeholder="example.com"
          aria-label={t('Domain')}
          value={name}
          onChange={(e) => setName(e.target.value)}
        />
        <Select label={t('Record type')} value={type} onChange={setType} options={DNS_TYPES.map((t) => ({ value: t, label: t }))} />
        <Button kind="primary" type="submit" busy={busy} disabled={!name.trim()}>
          {t('Look up')}
        </Button>
      </form>
      <div className="row">
        <Button small onClick={() => void attempt(() => caliboxApi.flushDns(api), t('DNS cache cleared'))}>
          {t('Clear DNS cache')}
        </Button>
        <Button small onClick={() => void attempt(() => caliboxApi.flushFakeIp(api), t('Fake-IP cleared'))}>
          {t('Clear Fake-IP')}
        </Button>
      </div>
      {answer && (
        <>
          <p className="muted">
            {answer.Status === 0
              ? t('Success, {0} record(s)', records.length)
              : t('Failed, response code {0}', answer.Status)}
            {answer.AD && t(', DNSSEC verified')}
          </p>
          {records.length > 0 && (
            <table className="table selectable">
              <thead>
                <tr>
                  <th>{t('Name')}</th>
                  <th style={{ width: 80 }}>{t('Type')}</th>
                  <th style={{ width: 80 }}>TTL</th>
                  <th>{t('Result')}</th>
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
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const [tab, setTab] = useState<'active' | 'mine' | 'dns'>('active');
  const [rules, setRules] = useState<RuleItem[] | null>(null);
  const [error, setError] = useState('');
  const [mine, setMine] = useState<RouteRulesView>({ slots: [], rules: [] });
  const [search, setSearch] = useState('');
  const [adding, setAdding] = useState(false);

  const load = useCallback(async () => {
    if (!running) return;
    try {
      const [a, b] = await Promise.all([caliboxApi.getRules(api), caliboxApi.getRouteRules(api)]);
      setRules(a.rules ?? []);
      setMine(b);
    } catch (err) {
      const text = err instanceof Error ? err.message : String(err);
      setError(text);
      setRules((prev) => {
        if (prev) notify(text, 'error');
        return prev;
      });
    }
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const shown = useMemo(() => {
    const q = search.trim().toLowerCase();
    const all = rules ?? [];
    return q ? all.filter((r) => `${r.type}\n${r.payload}\n${r.proxy}`.toLowerCase().includes(q)) : all;
  }, [rules, search]);

  const title = t('Rules');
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
          <SearchBox value={search} placeholder={t('Search rules')} onChange={setSearch} />
        ) : (
          tab === 'mine' && (
            <Button kind="primary" onClick={() => setAdding(true)}>
              <Plus size={15} />
              {t('Add rule')}
            </Button>
          )
        )
      }
    >
      <Tabs
        value={tab}
        onChange={setTab}
        options={[
          { value: 'active', label: t('All rules {0}', rules?.length ?? ''), icon: Route },
          { value: 'mine', label: t('Added by me {0}', rules ? list.length : ''), icon: UserPen },
          { value: 'dns', label: t('DNS lookup'), icon: Search },
        ]}
      />
      <TabPanel index={['active', 'mine', 'dns'].indexOf(tab)} className="fill">
      {tab === 'dns' && <DnsTest />}
      {tab !== 'dns' && !rules && (error ? <LoadFailed error={error} onRetry={load} /> : <Loading rows={8} />)}
      {tab === 'active' && rules &&
        (shown.length === 0 ? (
          <Empty title={t('No matching rule')} />
        ) : (
          <div className="scroll">
            <table className="table">
              <thead>
                <tr>
                  <th style={{ width: 170 }}>{t('Type')}</th>
                  <th>{t('Value')}</th>
                  <th style={{ width: '28%' }}>{t('Outbound')}</th>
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
                {t('Showing 500 of {0}. Search to find the rest.', shown.length)}
              </p>
            )}
          </div>
        ))}
      {tab === 'mine' && rules &&
        (list.length === 0 ? (
          <Empty
            title={t('No rules of your own')}
            hint={t('Rules you add apply at once, without editing the profile.')}
          />
        ) : (
          <div className="scroll">
            <table className="table">
              <thead>
                <tr>
                  <th style={{ width: 54 }}>{t('Enabled')}</th>
                  <th>{t('Rule')}</th>
                  <th style={{ width: 110 }}>{t('Slot')}</th>
                  <th style={{ width: 70 }}>{t('Priority')}</th>
                  <th style={{ width: '20%' }}>{t('Note')}</th>
                  <th style={{ width: 44 }} />
                </tr>
              </thead>
              <tbody>
                {list.map((r) => (
                  <tr key={r.id}>
                    <td>
                      <Switch
                        checked={r.enabled}
                        label={t('Enable {0}', r.rule)}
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
                        icon={t('Delete')}
                        onClick={() =>
                          askConfirm({
                            title: t('Delete this rule?'),
                            body: r.rule,
                            action: t('Delete'),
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
      </TabPanel>
      <AnimatePresence>{adding && <RuleDialog onClose={() => setAdding(false)} onDone={() => void load()} />}</AnimatePresence>
    </Page>
  );
}
