import { useCallback, useEffect, useMemo, useState } from 'react';
import { useAtomValue } from 'jotai';
import { Copy, Globe, Layers, Power, RefreshCw, Route, Search } from 'lucide-react';
import { Badge, Button, Modal, VirtualList } from '~/components/shared';
import { useI18n } from '~/i18n';
import { formatTimestamp } from '~/modules/profiles/utils';
import {
  collectRuleTypes,
  filterRules,
  formatDnsRecordType,
  indexRules,
  parseRuleProviders,
  type IndexedRule,
} from '~/modules/rules/utils';
import { coreStatusAtom, notify, useMihomoClient } from '~/store/app';
import styles from './RulesPage.module.css';

const DNS_RECORD_TYPES = ['A', 'AAAA', 'CNAME', 'TXT', 'MX', 'HTTPS'] as const;

export function RulesPage() {
  const { t, lang } = useI18n();
  const coreStatus = useAtomValue(coreStatusAtom);
  const client = useMihomoClient();

  type RulesList = Awaited<ReturnType<typeof client.getRules>>['rules'];
  type RuleProvidersList = ReturnType<typeof parseRuleProviders>;
  type DnsResult = Awaited<ReturnType<typeof client.queryDns>>;

  const [rules, setRules] = useState<RulesList>([]);
  const [providers, setProviders] = useState<RuleProvidersList>([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [updatingProviders, setUpdatingProviders] = useState<Record<string, boolean>>({});
  const [refreshingAllProviders, setRefreshingAllProviders] = useState(false);
  const [togglingRules, setTogglingRules] = useState<Record<number, boolean>>({});

  const [query, setQuery] = useState('');
  const [typeFilter, setTypeFilter] = useState('ALL');

  const [dnsOpen, setDnsOpen] = useState(false);
  const [dnsDomain, setDnsDomain] = useState('');
  const [dnsType, setDnsType] = useState<string>('A');
  const [dnsQuerying, setDnsQuerying] = useState(false);
  const [dnsResult, setDnsResult] = useState<DnsResult | null>(null);
  const [dnsError, setDnsError] = useState<string | null>(null);

  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);
  const isRunning = coreStatus.state === 'running';

  const loadRulesData = useCallback(async () => {
    if (coreStatus.state !== 'running') return;
    setLoading(true);
    try {
      const [rulesRes, providersRes] = await Promise.all([
        client.getRules(),
        client.getRuleProviders().catch(() => ({ providers: {} })),
      ]);
      setRules(rulesRes.rules ?? []);
      setProviders(parseRuleProviders(providersRes.providers ?? {}));
      setLoadError(null);
    } catch (err) {
      setLoadError(err instanceof Error ? err.message : String(err));
    } finally {
      setLoading(false);
    }
  }, [client, coreStatus.state]);

  useEffect(() => {
    if (coreStatus.state !== 'running') return;
    let cancelled = false;
    void Promise.all([
      client.getRules(),
      client.getRuleProviders().catch(() => ({ providers: {} })),
    ])
      .then(([rulesRes, providersRes]) => {
        if (cancelled) return;
        setRules(rulesRes.rules ?? []);
        setProviders(parseRuleProviders(providersRes.providers ?? {}));
        setLoadError(null);
      })
      .catch((err) => {
        if (cancelled) return;
        setLoadError(err instanceof Error ? err.message : String(err));
      });
    return () => {
      cancelled = true;
      setRules([]);
      setProviders([]);
      setLoadError(null);
    };
  }, [client, coreStatus.state]);

  useEffect(() => {
    const onRefresh = () => {
      void loadRulesData();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => window.removeEventListener('calibox:refresh', onRefresh);
  }, [loadRulesData]);

  const indexedRules = useMemo(() => indexRules(rules), [rules]);
  const ruleTypes = useMemo(() => collectRuleTypes(rules), [rules]);
  const filteredRules = useMemo(
    () => filterRules(indexedRules, query, typeFilter),
    [indexedRules, query, typeFilter]
  );

  const handleUpdateProvider = async (name: string) => {
    setUpdatingProviders((prev) => ({ ...prev, [name]: true }));
    try {
      await client.updateRuleProvider(name);
      notify(tr(`Updated rule provider: ${name}`, `已更新规则集: ${name}`), 'success');
      await loadRulesData();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setUpdatingProviders((prev) => ({ ...prev, [name]: false }));
    }
  };

  const handleRefreshAllProviders = async () => {
    if (providers.length === 0 || refreshingAllProviders) return;
    setRefreshingAllProviders(true);
    let updated = 0;
    let failed = 0;
    for (const provider of providers) {
      setUpdatingProviders((prev) => ({ ...prev, [provider.name]: true }));
      try {
        await client.updateRuleProvider(provider.name);
        updated++;
      } catch {
        failed++;
      } finally {
        setUpdatingProviders((prev) => ({ ...prev, [provider.name]: false }));
      }
    }
    setRefreshingAllProviders(false);
    await loadRulesData();
    if (failed > 0) {
      notify(
        tr(
          `Updated ${updated} provider(s), ${failed} failed`,
          `已更新 ${updated} 个规则集，${failed} 个失败`
        ),
        'error'
      );
    } else {
      notify(tr(`Updated ${updated} rule provider(s)`, `已更新 ${updated} 个规则集`), 'success');
    }
  };

  const handleQueryDns = async (e: React.FormEvent) => {
    e.preventDefault();
    const domain = dnsDomain.trim();
    if (!domain) {
      notify(tr('Enter a domain name to query', '请输入要查询的域名'), 'error');
      return;
    }
    setDnsQuerying(true);
    setDnsError(null);
    try {
      const res = await client.queryDns(domain, dnsType);
      setDnsResult(res);
    } catch (err) {
      setDnsResult(null);
      setDnsError(err instanceof Error ? err.message : String(err));
    } finally {
      setDnsQuerying(false);
    }
  };

  const handleCopyText = async (value: string) => {
    try {
      await navigator.clipboard.writeText(value);
      notify(tr(`Copied: ${value}`, `已复制: ${value}`), 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleToggleRule = async (rule: IndexedRule) => {
    if (togglingRules[rule.index]) return;
    const prevDisabled = Boolean(rule.extra?.disabled);
    const nextDisabled = !prevDisabled;

    setTogglingRules((prev) => ({ ...prev, [rule.index]: true }));
    setRules((prev) =>
      prev.map((item, idx) =>
        idx === rule.index ? { ...item, extra: { ...item.extra, disabled: nextDisabled } } : item
      )
    );

    try {
      await client.toggleRulesDisabled({ [rule.index]: nextDisabled });
    } catch (err) {
      setRules((prev) =>
        prev.map((item, idx) =>
          idx === rule.index ? { ...item, extra: { ...item.extra, disabled: prevDisabled } } : item
        )
      );
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setTogglingRules((prev) => ({ ...prev, [rule.index]: false }));
    }
  };

  return (
    <div className="app-page-inner">
      <div className={styles.page}>
        {/* Top Toolbar */}
        <div className={styles.toolbar}>
          <div className={styles.leftControls}>
            <div className={styles.searchWrap}>
              <Search size={14} className={styles.searchIcon} />
              <input
                data-search-input="true"
                className={styles.searchInput}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t(
                  'rules.search',
                  tr('Search rules by type, payload, or proxy...', '按类型、内容或策略搜索规则...')
                )}
              />
            </div>

            <select
              className={styles.select}
              aria-label={t('rules.allTypes', tr('All Types', '全部类型'))}
              value={typeFilter}
              onChange={(e) => setTypeFilter(e.target.value)}
            >
              <option value="ALL">{t('rules.allTypes', tr('All Types', '全部类型'))}</option>
              {ruleTypes.map((rt) => (
                <option key={rt} value={rt}>
                  {rt}
                </option>
              ))}
            </select>

            <Badge tone="neutral">
              <span className="tabular">
                {filteredRules.length} / {indexedRules.length}
              </span>
            </Badge>
          </div>

          <div className={styles.rightControls}>
            <Button
              size="sm"
              variant="outline"
              disabled={!isRunning || loading}
              onClick={() => void loadRulesData()}
            >
              <RefreshCw size={14} />
              {t('rules.refresh', tr('Refresh', '刷新'))}
            </Button>
            <Button
              size="sm"
              variant="tonal"
              disabled={!isRunning}
              onClick={() => setDnsOpen(true)}
            >
              <Globe size={14} />
              {t('rules.dnsLookup', tr('DNS Lookup', 'DNS 查询'))}
            </Button>
          </div>
        </div>

        {loadError && <div className={styles.errorBox}>{loadError}</div>}

        {!isRunning ? (
          <div className={styles.empty}>
            <Route size={28} />
            <div>
              {tr(
                'Core is stopped. Start Mihomo core to inspect active routing rules and providers.',
                '内核未运行，请先启动 Mihomo 内核以查看路由规则与规则集。'
              )}
            </div>
          </div>
        ) : (
          <>
            {/* Rule Providers */}
            {providers.length > 0 && (
              <section className={styles.providersSection}>
                <div className={styles.providersHeader}>
                  <h3 className={styles.providersTitle}>
                    <Layers size={16} />
                    {t('rules.providers', tr('Rule Providers', '规则集合'))}
                    <Badge tone="neutral">{providers.length}</Badge>
                  </h3>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={refreshingAllProviders}
                    onClick={() => void handleRefreshAllProviders()}
                  >
                    <RefreshCw size={13} />
                    {refreshingAllProviders
                      ? tr('Refreshing...', '更新中...')
                      : t('rules.refreshAll', tr('Refresh All', '全部更新'))}
                  </Button>
                </div>

                <div className={styles.providersGrid}>
                  {providers.map((p) => {
                    const busy = Boolean(updatingProviders[p.name]);
                    return (
                      <div key={p.name} className={styles.providerCard}>
                        <div className={styles.providerTop}>
                          <span className={styles.providerName} title={p.name}>
                            {p.name}
                          </span>
                          <Button
                            size="sm"
                            variant="outline"
                            disabled={busy || refreshingAllProviders}
                            onClick={() => void handleUpdateProvider(p.name)}
                          >
                            <RefreshCw size={12} />
                            {busy ? tr('Updating', '更新中') : tr('Refresh', '更新')}
                          </Button>
                        </div>

                        <div className={styles.providerBadges}>
                          {p.behavior && <Badge tone="accent">{p.behavior}</Badge>}
                          <Badge>{p.vehicleType}</Badge>
                        </div>

                        <div className={styles.providerMeta}>
                          <span className="tabular">
                            {p.ruleCount} {tr('rules', '条规则')}
                          </span>
                          <span>{p.updatedAt ? formatTimestamp(p.updatedAt, lang) : '—'}</span>
                        </div>
                      </div>
                    );
                  })}
                </div>
              </section>
            )}

            {/* Virtualized Rules List */}
            {filteredRules.length === 0 ? (
              <div className={styles.empty}>
                <Route size={26} />
                <div>
                  {indexedRules.length === 0
                    ? tr('No routing rules loaded.', '暂无路由规则。')
                    : t('rules.noRules', tr('No matching rules', '没有匹配的规则'))}
                </div>
              </div>
            ) : (
              <div className={styles.listCard}>
                <div className={styles.listViewport}>
                  <VirtualList
                    items={filteredRules}
                    itemHeight={44}
                    height="100%"
                    overscan={8}
                    getKey={(r) => r.index}
                    renderItem={(rule: IndexedRule) => {
                      const isDisabled = Boolean(rule.extra?.disabled);
                      const hitCount = rule.extra?.hitCount;
                      const hasHits = typeof hitCount === 'number' && hitCount > 0;
                      const hasSize = typeof rule.size === 'number' && rule.size >= 0;
                      const toggling = Boolean(togglingRules[rule.index]);

                      return (
                        <div
                          className={`${styles.ruleRow} ${isDisabled ? styles.ruleRowDisabled : ''}`}
                        >
                          <span className={styles.ruleIndex}>#{rule.index}</span>
                          <div className={styles.ruleTypeCell}>
                            <Badge>{rule.type}</Badge>
                          </div>
                          <span className={styles.rulePayload} title={rule.payload}>
                            {rule.payload || '—'}
                          </span>
                          <div className={styles.ruleRightCell}>
                            {hasSize && (
                              <Badge tone="neutral" title={tr('Rule set size', '规则集条目数')}>
                                <span className="tabular">
                                  {rule.size} {tr('rules', '条')}
                                </span>
                              </Badge>
                            )}
                            {hasHits && (
                              <Badge tone="success" title={tr('Hit count', '命中次数')}>
                                <span className="tabular">
                                  {hitCount} {tr('hits', '命中')}
                                </span>
                              </Badge>
                            )}
                            {isDisabled && (
                              <Badge tone="warning">
                                {t('rules.disabled', tr('Disabled', '已禁用'))}
                              </Badge>
                            )}
                            <div className={styles.ruleProxyCell}>
                              <Badge tone="accent" title={rule.proxy}>
                                <span className={styles.ruleProxyText}>{rule.proxy}</span>
                              </Badge>
                            </div>
                            <button
                              type="button"
                              className={`${styles.ruleToggleBtn} ${isDisabled ? styles.ruleToggleBtnDisabled : ''}`}
                              disabled={toggling}
                              title={
                                isDisabled
                                  ? t('rules.enable', tr('Enable rule', '启用规则'))
                                  : t('rules.disable', tr('Disable rule', '禁用规则'))
                              }
                              aria-label={
                                isDisabled
                                  ? t('rules.enable', tr('Enable rule', '启用规则'))
                                  : t('rules.disable', tr('Disable rule', '禁用规则'))
                              }
                              aria-pressed={!isDisabled}
                              onClick={() => void handleToggleRule(rule)}
                            >
                              <Power size={13} />
                            </button>
                          </div>
                        </div>
                      );
                    }}
                  />
                </div>
              </div>
            )}
          </>
        )}
      </div>

      {/* DNS Lookup Modal */}
      <Modal
        open={dnsOpen}
        title={t('rules.dnsLookup', tr('DNS Lookup', 'DNS 查询'))}
        onClose={() => setDnsOpen(false)}
      >
        <form className={styles.dnsForm} onSubmit={(e) => void handleQueryDns(e)}>
          <input
            className={styles.dnsInput}
            value={dnsDomain}
            onChange={(e) => setDnsDomain(e.target.value)}
            placeholder={t('rules.dnsPlaceholder', 'example.com')}
          />
          <select
            className={styles.select}
            value={dnsType}
            onChange={(e) => setDnsType(e.target.value)}
          >
            {DNS_RECORD_TYPES.map((rt) => (
              <option key={rt} value={rt}>
                {rt}
              </option>
            ))}
          </select>
          <Button type="submit" variant="primary" disabled={dnsQuerying || !isRunning}>
            {dnsQuerying
              ? tr('Querying...', '查询中...')
              : t('rules.dnsQuery', tr('Query', '查询'))}
          </Button>
        </form>

        {dnsError && <div className={styles.errorBox}>{dnsError}</div>}

        {dnsResult && (
          <div>
            <div className={styles.dnsMeta}>
              <Badge tone={dnsResult.Status === 0 ? 'success' : 'warning'}>
                Status: {dnsResult.Status}
              </Badge>
              <span className="tabular">
                {(dnsResult.Answer ?? []).length} {tr('answer(s)', '条记录')}
              </span>
            </div>

            {!dnsResult.Answer || dnsResult.Answer.length === 0 ? (
              <div className={styles.empty} style={{ padding: '20px 12px' }}>
                {tr('No DNS answer records returned.', '未返回 DNS 解析记录。')}
              </div>
            ) : (
              <div className={styles.dnsList}>
                {dnsResult.Answer.map((ans, idx) => (
                  <div key={`${ans.name}-${ans.type}-${ans.data}-${idx}`} className={styles.dnsRow}>
                    <span className={styles.dnsName} title={ans.name}>
                      {ans.name}
                    </span>
                    <Badge>{formatDnsRecordType(ans.type)}</Badge>
                    <span className={styles.dnsTtl}>{ans.TTL}s</span>
                    <button
                      type="button"
                      className={styles.dnsDataBtn}
                      title={tr('Click to copy', '点击复制')}
                      onClick={() => void handleCopyText(ans.data)}
                    >
                      <span className={styles.dnsDataText}>{ans.data}</span>
                      <Copy size={12} />
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </Modal>
    </div>
  );
}
