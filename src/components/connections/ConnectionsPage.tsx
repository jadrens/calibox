import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useAtom, useAtomValue } from 'jotai';
import { Copy, Pause, Play, Plus, RefreshCw, Search, Trash2, X } from 'lucide-react';
import { tauriApi } from '../../api/tauri';
import { useI18n } from '../../i18n';
import {
  computeConnectionSpeeds,
  filterAndSortConnections,
  formatDuration,
  formatSpeed,
  type ByteSample,
  type ConnectionSortKey,
  type ConnectionWithSpeed,
} from '../../modules/connections/utils';
import { formatBytes } from '../../modules/profiles/utils';
import {
  activeTabAtom,
  appSettingsAtom,
  coreStatusAtom,
  notify,
  useMihomoClient,
} from '../../store/app';
import type { AppSettings } from '../../types/ipc';
import type { ConnectionsSnapshot } from '../../types/mihomo';
import { BrandIcon, geositeBrandKey, VirtualList } from '../shared';
import styles from './ConnectionsPage.module.css';

type PrependRuleType = 'DOMAIN-SUFFIX' | 'PROCESS-NAME' | 'IP-CIDR';

function collectTopCounts(values: string[], limit: number): string[] {
  const counts = new Map<string, number>();
  for (const raw of values) {
    const val = raw.trim();
    if (!val) continue;
    counts.set(val, (counts.get(val) ?? 0) + 1);
  }
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .slice(0, limit)
    .map(([val]) => val);
}

export function ConnectionsPage() {
  const { t, lang } = useI18n();
  const activeTab = useAtomValue(activeTabAtom);
  const [appSettings, setAppSettings] = useAtom(appSettingsAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const client = useMihomoClient();

  const [connections, setConnections] = useState<ConnectionWithSpeed[]>([]);
  const [downloadTotal, setDownloadTotal] = useState(0);
  const [uploadTotal, setUploadTotal] = useState(0);
  const [totalDownSpeed, setTotalDownSpeed] = useState(0);
  const [totalUpSpeed, setTotalUpSpeed] = useState(0);
  const [paused, setPaused] = useState(false);
  const [query, setQuery] = useState('');
  const [sortBy, setSortBy] = useState<ConnectionSortKey>('time');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [selectedSnapshot, setSelectedSnapshot] = useState<ConnectionWithSpeed | null>(null);
  const [builderRuleType, setBuilderRuleType] = useState<PrependRuleType>('DOMAIN-SUFFIX');
  const [builderTarget, setBuilderTarget] = useState<string>('DIRECT');
  const [savingRule, setSavingRule] = useState(false);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const prevSamplesRef = useRef<Map<string, ByteSample>>(new Map());
  const pollGenRef = useRef(0);
  const pausedRef = useRef(paused);
  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);

  const closeModal = useCallback(() => {
    setSelectedId(null);
    setSelectedSnapshot(null);
  }, []);

  useEffect(() => {
    pausedRef.current = paused;
    if (paused) {
      pollGenRef.current += 1;
    }
  }, [paused]);

  useEffect(() => {
    if (coreStatus.state !== 'running') {
      pollGenRef.current += 1;
      prevSamplesRef.current.clear();
      return;
    }
    return () => {
      pollGenRef.current += 1;
      prevSamplesRef.current.clear();
      setConnections([]);
      setTotalDownSpeed(0);
      setTotalUpSpeed(0);
      setSelectedId(null);
      setSelectedSnapshot(null);
    };
  }, [coreStatus.state]);

  useEffect(() => {
    if (!selectedId) return;
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        closeModal();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [selectedId, closeModal]);

  const applySnapshot = useCallback((snap: ConnectionsSnapshot) => {
    const ts = Date.now();
    const computed = computeConnectionSpeeds(snap, prevSamplesRef.current, ts);
    prevSamplesRef.current = computed.nextSamples;
    setConnections(computed.items);
    setDownloadTotal(snap.downloadTotal ?? 0);
    setUploadTotal(snap.uploadTotal ?? 0);
    setTotalDownSpeed(computed.totalDownSpeed);
    setTotalUpSpeed(computed.totalUpSpeed);
    setNowMs(ts);
  }, []);

  const fetchSnapshot = useCallback(async () => {
    if (coreStatus.state !== 'running' || pausedRef.current) return;
    const gen = ++pollGenRef.current;
    try {
      const snap = await client.getConnections();
      if (gen !== pollGenRef.current || pausedRef.current) return;
      applySnapshot(snap);
    } catch {
      // Ignore transient poll errors when core is stopping/restarting
    }
  }, [client, coreStatus.state, applySnapshot]);

  useEffect(() => {
    if (activeTab !== 'connections' || coreStatus.state !== 'running' || paused) return;
    const unsubscribe = client.subscribeConnections((snap) => {
      if (pausedRef.current) return;
      applySnapshot(snap);
    });
    return () => {
      pollGenRef.current += 1;
      unsubscribe();
    };
  }, [activeTab, client, coreStatus.state, paused, applySnapshot]);

  useEffect(() => {
    const onRefresh = () => {
      void fetchSnapshot();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => window.removeEventListener('calibox:refresh', onRefresh);
  }, [fetchSnapshot]);

  const selected = useMemo(
    () => (selectedId ? (connections.find((c) => c.id === selectedId) ?? selectedSnapshot) : null),
    [selectedId, connections, selectedSnapshot]
  );

  const visibleConnections = useMemo(
    () => filterAndSortConnections(connections, query, sortBy),
    [connections, query, sortBy]
  );

  const { topHosts, topProcesses } = useMemo(() => {
    const hosts = collectTopCounts(
      connections.map(
        (c) => c.metadata.host || c.metadata.sniffHost || c.metadata.destinationIP || ''
      ),
      3
    );
    const processes = collectTopCounts(
      connections.map((c) => c.metadata.process || ''),
      3
    );
    return { topHosts: hosts, topProcesses: processes };
  }, [connections]);

  const ruleHost = (selected?.metadata.host || selected?.metadata.sniffHost || '').trim();
  const ruleProcess = (selected?.metadata.process || '').trim();
  const ruleDestIp = (selected?.metadata.destinationIP || '').trim();

  const availableRuleTypes: PrependRuleType[] = [
    ...(ruleHost ? (['DOMAIN-SUFFIX'] as const) : []),
    ...(ruleProcess ? (['PROCESS-NAME'] as const) : []),
    ...(ruleDestIp ? (['IP-CIDR'] as const) : []),
  ];
  const effectiveRuleType: PrependRuleType = availableRuleTypes.includes(builderRuleType)
    ? builderRuleType
    : (availableRuleTypes[0] ?? 'DOMAIN-SUFFIX');

  const chainTarget = selected?.chains[selected.chains.length - 1]?.trim() ?? '';
  const targetOptions = Array.from(
    new Set(['DIRECT', 'REJECT', 'Proxy', ...(chainTarget ? [chainTarget] : [])])
  );
  const effectiveTarget = targetOptions.includes(builderTarget) ? builderTarget : targetOptions[0];

  const previewPrependRule = (() => {
    if (!selected) return '';
    if (effectiveRuleType === 'DOMAIN-SUFFIX') {
      return ruleHost ? `DOMAIN-SUFFIX,${ruleHost},${effectiveTarget}` : '';
    }
    if (effectiveRuleType === 'PROCESS-NAME') {
      return ruleProcess ? `PROCESS-NAME,${ruleProcess},${effectiveTarget}` : '';
    }
    if (!ruleDestIp) return '';
    const cidr = ruleDestIp.includes(':') ? `${ruleDestIp}/128` : `${ruleDestIp}/32`;
    return `IP-CIDR,${cidr},${effectiveTarget},no-resolve`;
  })();

  const handleAddPrependRule = async () => {
    if (!previewPrependRule || savingRule) return;
    setSavingRule(true);
    try {
      const existingRules = appSettings.configOverrides?.prependRules ?? [];
      const alreadyExists = existingRules.includes(previewPrependRule);
      const nextRules = alreadyExists ? existingRules : [...existingRules, previewPrependRule];
      const nextSettings: AppSettings = {
        ...appSettings,
        configOverrides: {
          ...appSettings.configOverrides,
          prependRules: nextRules,
        },
      };
      const saved = await tauriApi.updateAppSettings(nextSettings);
      setAppSettings(saved);
      notify(
        alreadyExists
          ? tr(`Rule already exists: ${previewPrependRule}`, `规则已存在: ${previewPrependRule}`)
          : tr(
              `Added prepend rule: ${previewPrependRule}`,
              `已添加前置规则: ${previewPrependRule}`
            ),
        'success'
      );
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setSavingRule(false);
    }
  };

  const handleCloseOne = async (id: string) => {
    try {
      await client.closeConnection(id);
      setConnections((prev) => prev.filter((c) => c.id !== id));
      if (selectedId === id) closeModal();
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleCloseAll = async () => {
    try {
      await client.closeAllConnections();
      setConnections([]);
      closeModal();
      notify(tr('All connections closed', '已断开全部连接'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleCloseFiltered = async () => {
    const targets = visibleConnections;
    if (targets.length === 0) return;
    try {
      const results = await Promise.allSettled(targets.map((c) => client.closeConnection(c.id)));
      const closedIds = new Set<string>();
      results.forEach((res, idx) => {
        if (res.status === 'fulfilled') {
          closedIds.add(targets[idx].id);
        }
      });
      if (closedIds.size > 0) {
        setConnections((prev) => prev.filter((c) => !closedIds.has(c.id)));
        if (selectedId && closedIds.has(selectedId)) {
          closeModal();
        }
      }
      void fetchSnapshot();
      notify(
        tr(`Closed ${closedIds.size} filtered connections`, `已断开 ${closedIds.size} 个筛选连接`),
        closedIds.size > 0 ? 'success' : 'error'
      );
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const rawCloseFilteredLabel = t('connections.closeFiltered', tr('Close Filtered', '关闭筛选'));
  const closeFilteredText = rawCloseFilteredLabel.includes('{{count}}')
    ? rawCloseFilteredLabel.replaceAll('{{count}}', String(visibleConnections.length))
    : `${rawCloseFilteredLabel} (${visibleConnections.length})`;

  const handleCopyJson = async (conn: ConnectionWithSpeed) => {
    try {
      await navigator.clipboard.writeText(JSON.stringify(conn, null, 2));
      notify(tr('JSON copied to clipboard', '已复制 JSON'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const sortOptions: Array<{ key: ConnectionSortKey; label: string }> = [
    { key: 'time', label: tr('Time', '时间') },
    { key: 'download', label: tr('Download', '下载') },
    { key: 'upload', label: tr('Upload', '上传') },
    { key: 'speed', label: tr('Speed', '速度') },
  ];

  return (
    <div className={styles.page}>
      <div className={styles.summaryBar}>
        <div className={styles.stats}>
          <div className={styles.statItem}>
            <span className={styles.statLabel}>
              {t('connections.active', tr('Active', '活跃连接'))}
            </span>
            <span className={styles.statValue}>{visibleConnections.length}</span>
          </div>
          <div className={styles.statItem}>
            <span className={styles.statLabel}>
              {t('connections.download', tr('Download', '总下载'))}
            </span>
            <span className={`${styles.statValue} ${styles.downText}`}>
              {formatBytes(downloadTotal)} ({formatSpeed(totalDownSpeed)})
            </span>
          </div>
          <div className={styles.statItem}>
            <span className={styles.statLabel}>
              {t('connections.upload', tr('Upload', '总上传'))}
            </span>
            <span className={`${styles.statValue} ${styles.upText}`}>
              {formatBytes(uploadTotal)} ({formatSpeed(totalUpSpeed)})
            </span>
          </div>
        </div>

        <div className={styles.actions}>
          <button
            type="button"
            className={styles.btn}
            onClick={() => void fetchSnapshot()}
            disabled={coreStatus.state !== 'running' || paused}
            title={t('connections.refresh', tr('Refresh', '刷新'))}
          >
            <RefreshCw size={14} />
            {t('connections.refresh', tr('Refresh', '刷新'))}
          </button>
          <button type="button" className={styles.btn} onClick={() => setPaused((p) => !p)}>
            {paused ? <Play size={14} /> : <Pause size={14} />}
            {paused ? tr('Resume', '继续') : tr('Pause', '暂停')}
          </button>
          {query.trim().length > 0 && visibleConnections.length > 0 && (
            <button
              type="button"
              className={`${styles.btn} ${styles.btnDanger}`}
              onClick={() => void handleCloseFiltered()}
              disabled={coreStatus.state !== 'running'}
            >
              <Trash2 size={14} />
              {closeFilteredText}
            </button>
          )}
          <button
            type="button"
            className={`${styles.btn} ${styles.btnDanger}`}
            onClick={() => void handleCloseAll()}
            disabled={coreStatus.state !== 'running' || connections.length === 0}
          >
            <Trash2 size={14} />
            {tr('Close All', '全部断开')}
          </button>
        </div>
      </div>

      <div className={styles.toolbar}>
        <div className={styles.searchWrap}>
          <Search size={15} className={styles.searchIcon} />
          <input
            data-search-input="true"
            className={styles.searchInput}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={tr(
              'Filter by host, IP, process, rule, or chain...',
              '搜索域名、IP、进程、规则或链路...'
            )}
          />
        </div>

        <div className={styles.segmented}>
          {sortOptions.map((opt) => (
            <button
              key={opt.key}
              type="button"
              className={`${styles.segBtn} ${sortBy === opt.key ? styles.segBtnActive : ''}`}
              onClick={() => setSortBy(opt.key)}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      {coreStatus.state === 'running' && (topHosts.length > 0 || topProcesses.length > 0) && (
        <div className={styles.quickFilters}>
          <button
            type="button"
            className={`${styles.filterChip} ${query.trim() === '' ? styles.filterChipActive : ''}`}
            onClick={() => setQuery('')}
          >
            {t('connections.all', tr('All', '全部'))}
          </button>
          {topHosts.map((host) => {
            const active = query.trim().toLowerCase() === host.toLowerCase();
            return (
              <button
                key={`host:${host}`}
                type="button"
                className={`${styles.filterChip} ${active ? styles.filterChipActive : ''}`}
                title={host}
                onClick={() => setQuery(host)}
              >
                {host}
              </button>
            );
          })}
          {topProcesses.map((proc) => {
            const active = query.trim().toLowerCase() === proc.toLowerCase();
            return (
              <button
                key={`proc:${proc}`}
                type="button"
                className={`${styles.filterChip} ${styles.filterChipProcess} ${active ? styles.filterChipActive : ''}`}
                title={proc}
                onClick={() => setQuery(proc)}
              >
                {proc}
              </button>
            );
          })}
        </div>
      )}

      {coreStatus.state !== 'running' ? (
        <div className={styles.empty}>
          {tr('Mihomo core is not running.', 'Mihomo 内核未运行。')}
        </div>
      ) : visibleConnections.length === 0 ? (
        <div className={styles.empty}>
          {tr('No matching active connections.', '暂无匹配的活跃连接。')}
        </div>
      ) : (
        <div className={styles.listWrap}>
          <VirtualList
            className={styles.list}
            items={visibleConnections}
            itemHeight={68}
            height="100%"
            overscan={8}
            getKey={(c) => c.id}
            renderItem={(conn) => {
              const m = conn.metadata;
              const host = m.host || m.sniffHost || `${m.destinationIP}:${m.destinationPort}`;
              const chainDisplay = [...conn.chains].reverse().join(' → ');
              return (
                <div className={styles.row}>
                  <button
                    type="button"
                    className={styles.rowMain}
                    onClick={() => {
                      const rowHost = (m.host || m.sniffHost || '').trim();
                      const rowProc = (m.process || '').trim();
                      const rowChain = conn.chains[conn.chains.length - 1]?.trim();
                      setSelectedId(conn.id);
                      setSelectedSnapshot(conn);
                      setBuilderRuleType(
                        rowHost ? 'DOMAIN-SUFFIX' : rowProc ? 'PROCESS-NAME' : 'IP-CIDR'
                      );
                      setBuilderTarget(rowChain || 'DIRECT');
                    }}
                  >
                    <div className={styles.hostCol}>
                      <div className={styles.hostName} title={host}>
                        {host}
                      </div>
                      <div className={styles.subMeta}>
                        <span className={styles.tag}>{m.network.toUpperCase()}</span>
                        {m.type && <span className={styles.tag}>{m.type}</span>}
                        {m.process && <span className={styles.processName}>{m.process}</span>}
                        <span>{formatDuration(conn.start, nowMs)}</span>
                      </div>
                    </div>

                    <div className={styles.chainCol}>
                      <div className={styles.chainText} title={chainDisplay}>
                        {chainDisplay || 'DIRECT'}
                      </div>
                      <div
                        className={styles.ruleText}
                        style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}
                      >
                        {conn.rule.toLowerCase() === 'geosite' &&
                          conn.rulePayload &&
                          geositeBrandKey(conn.rulePayload) && (
                            <BrandIcon name={conn.rulePayload} size={13} geosite />
                          )}
                        <span>
                          {conn.rule}
                          {conn.rulePayload ? ` (${conn.rulePayload})` : ''}
                        </span>
                      </div>
                    </div>

                    <div className={styles.trafficCol}>
                      <span className={styles.downText}>
                        ↓ {formatBytes(conn.download)} · {formatSpeed(conn.downSpeed)}
                      </span>
                      <span className={styles.upText}>
                        ↑ {formatBytes(conn.upload)} · {formatSpeed(conn.upSpeed)}
                      </span>
                    </div>
                  </button>

                  <button
                    type="button"
                    className={styles.closeIconBtn}
                    title={tr('Close connection', '断开连接')}
                    aria-label={tr('Close connection', '断开连接')}
                    onClick={() => void handleCloseOne(conn.id)}
                  >
                    <X size={14} />
                  </button>
                </div>
              );
            }}
          />
        </div>
      )}

      {selected && (
        <div className={styles.backdrop}>
          <button
            type="button"
            className={styles.backdropBtn}
            aria-label={tr('Close dialog', '关闭弹窗')}
            onClick={closeModal}
          />
          <div className={styles.modal} role="dialog" aria-modal="true">
            <div className={styles.modalHeader}>
              <h3 className={styles.modalTitle}>
                {selected.metadata.host ||
                  selected.metadata.sniffHost ||
                  selected.metadata.destinationIP}
              </h3>
              <button
                type="button"
                className={styles.btn}
                aria-label={tr('Close dialog', '关闭弹窗')}
                title={tr('Close dialog', '关闭弹窗')}
                onClick={closeModal}
              >
                <X size={15} />
              </button>
            </div>

            <div className={styles.kvGrid}>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Source', '来源')}</span>
                <span className={styles.kvVal}>
                  {selected.metadata.sourceIP}:{selected.metadata.sourcePort}
                </span>
              </div>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Destination', '目标')}</span>
                <span className={styles.kvVal}>
                  {selected.metadata.destinationIP}:{selected.metadata.destinationPort}
                </span>
              </div>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Network / Type', '协议 / 类型')}</span>
                <span className={styles.kvVal}>
                  {selected.metadata.network} / {selected.metadata.type}
                </span>
              </div>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Process', '进程')}</span>
                <span className={styles.kvVal}>
                  {selected.metadata.processPath || selected.metadata.process || '—'}
                </span>
              </div>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Rule', '规则')}</span>
                <span className={styles.kvVal}>
                  {selected.rule}
                  {selected.rulePayload ? `: ${selected.rulePayload}` : ''}
                </span>
              </div>
              <div className={styles.kvItem}>
                <span className={styles.kvKey}>{tr('Chains', '代理链')}</span>
                <span className={styles.kvVal}>{[...selected.chains].reverse().join(' → ')}</span>
              </div>
            </div>

            {availableRuleTypes.length > 0 && (
              <div className={styles.ruleBuilder}>
                <div className={styles.ruleBuilderHeader}>
                  <span className={styles.ruleBuilderTitle}>
                    {t('connections.quickRule', tr('1-Click Rule Builder', '一键规则构建'))}
                  </span>
                  {previewPrependRule && (
                    <code className={styles.rulePreview}>{previewPrependRule}</code>
                  )}
                </div>
                <div className={styles.ruleBuilderControls}>
                  <select
                    className={styles.ruleSelect}
                    aria-label={t('connections.ruleType', tr('Rule type', '规则类型'))}
                    value={effectiveRuleType}
                    onChange={(e) => setBuilderRuleType(e.target.value as PrependRuleType)}
                  >
                    {availableRuleTypes.map((rt) => (
                      <option key={rt} value={rt}>
                        {rt}
                      </option>
                    ))}
                  </select>
                  <select
                    className={styles.ruleSelect}
                    aria-label={t('connections.ruleTarget', tr('Rule target', '目标策略'))}
                    value={effectiveTarget}
                    onChange={(e) => setBuilderTarget(e.target.value)}
                  >
                    {targetOptions.map((targetOpt) => (
                      <option key={targetOpt} value={targetOpt}>
                        {targetOpt}
                      </option>
                    ))}
                  </select>
                  <button
                    type="button"
                    className={`${styles.btn} ${styles.btnPrimary}`}
                    disabled={!previewPrependRule || savingRule}
                    onClick={() => void handleAddPrependRule()}
                  >
                    <Plus size={14} />
                    {t('connections.addPrependRule', tr('Add Prepend Rule', '添加前置规则'))}
                  </button>
                </div>
              </div>
            )}

            <pre className={styles.jsonBox}>{JSON.stringify(selected, null, 2)}</pre>

            <div className={styles.actions} style={{ justifyContent: 'flex-end' }}>
              <button
                type="button"
                className={styles.btn}
                onClick={() => void handleCopyJson(selected)}
              >
                <Copy size={14} />
                {tr('Copy JSON', '复制 JSON')}
              </button>
              <button
                type="button"
                className={`${styles.btn} ${styles.btnDanger}`}
                onClick={() => void handleCloseOne(selected.id)}
              >
                <X size={14} />
                {tr('Close Connection', '断开此连接')}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
