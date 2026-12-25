import { useAtomValue } from 'jotai';
import { ArrowRightLeft, Gauge, Globe, PinOff, RefreshCw, Zap } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, EmptyState, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { delayColor } from '~/utils/format';
import { foldRelayNodes, parseGroupName } from '~/utils/relayNames';
import { DialerModal, DialersPanel } from './DialersPanel';

type SubView = 'groups' | 'dialers';
type LayoutMode = 'tab' | 'list';
type Density = 'comfortable' | 'standard' | 'minimal';
type SortMode = 'default' | 'latency-asc' | 'latency-desc' | 'name-asc';

const GROUP_TYPES = new Set(['Selector', 'URLTest', 'Fallback', 'LoadBalance', 'Relay']);

function getLatestDelay(item: ProxyItem | undefined): number | null {
  if (!item?.history?.length) return null;
  const last = item.history[item.history.length - 1];
  return typeof last.delay === 'number' ? last.delay : null;
}

export function ProxiesPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);

  const [subView, setSubView] = useState<SubView>('groups');
  const [layout, setLayout] = useState<LayoutMode>('tab');
  const [density, setDensity] = useState<Density>('standard');
  const [sortMode, setSortMode] = useState<SortMode>('default');
  const [hideUnavailable, setHideUnavailable] = useState(false);
  const [search, setSearch] = useState('');

  const [proxiesMap, setProxiesMap] = useState<Record<string, ProxyItem>>({});
  const [dialersMap, setDialersMap] = useState<Record<string, DialerInfo>>({});
  const [activeDrawer, setActiveDrawer] = useState<string>('');
  const [activeGroup, setActiveGroup] = useState<string>('');
  const [testingGroup, setTestingGroup] = useState<string | null>(null);
  const [testingNode, setTestingNode] = useState<string | null>(null);
  const [dialerModalTarget, setDialerModalTarget] = useState<string | null>(null);
  const [popover, setPopover] = useState<{
    group: string;
    x: number;
    y: number;
    variants: Array<{ name: string; tag: string | null }>;
  } | null>(null);

  const isRunning = coreStatus.state === 'running';

  const loadAll = useCallback(async () => {
    if (!isRunning) {
      setProxiesMap({});
      setDialersMap({});
      return;
    }
    try {
      const [pRes, dRes] = await Promise.all([
        caliboxApi.getProxies(apiConfig),
        caliboxApi.getDialers(apiConfig).catch(() => ({ dialers: {} })),
      ]);
      setProxiesMap(pRes.proxies ?? {});
      setDialersMap(dRes.dialers ?? {});
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    void loadAll();
    const handler = () => void loadAll();
    window.addEventListener('calibox:refresh', handler);
    return () => window.removeEventListener('calibox:refresh', handler);
  }, [loadAll]);

  const groups = useMemo(() => {
    return Object.values(proxiesMap)
      .filter((p) => !p.hidden && (GROUP_TYPES.has(p.type) || (p.all && p.all.length > 0)))
      .sort((a, b) => a.name.localeCompare(b.name));
  }, [proxiesMap]);

  const drawers = useMemo(() => {
    const set = new Set<string>();
    for (const g of groups) {
      const { drawer } = parseGroupName(g.name);
      if (drawer) set.add(drawer);
    }
    return Array.from(set);
  }, [groups]);

  useEffect(() => {
    if (drawers.length > 0 && !drawers.includes(activeDrawer)) {
      setActiveDrawer(drawers[0]);
    }
  }, [drawers, activeDrawer]);

  const visibleGroups = useMemo(() => {
    if (drawers.length === 0 || !activeDrawer) return groups;
    return groups.filter((g) => {
      const { drawer } = parseGroupName(g.name);
      return drawer === activeDrawer || drawer === null;
    });
  }, [groups, drawers, activeDrawer]);

  useEffect(() => {
    if (visibleGroups.length > 0 && !visibleGroups.some((g) => g.name === activeGroup)) {
      setActiveGroup(visibleGroups[0].name);
    }
  }, [visibleGroups, activeGroup]);

  const handleSelect = async (group: string, node: string) => {
    try {
      await caliboxApi.selectProxy(apiConfig, group, node);
      setPopover(null);
      await loadAll();
      void tauriApi.syncTrayProxies().catch(() => {});
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleUnpin = async (group: string) => {
    try {
      await caliboxApi.unpinGroup(apiConfig, group);
      await loadAll();
      notify(isZh ? '已解除手动固定' : 'Group unpinned', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleTestNode = async (name: string) => {
    setTestingNode(name);
    try {
      const res = await caliboxApi.testProxyDelay(apiConfig, name);
      await loadAll();
      notify(`${name}: ${res.delay ?? 0} ms`, res.delay && res.delay > 0 ? 'success' : 'error');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setTestingNode(null);
    }
  };

  const handleTestGroup = async (groupName: string) => {
    setTestingGroup(groupName);
    try {
      await caliboxApi.testGroupDelay(apiConfig, groupName);
      await loadAll();
      notify(isZh ? `${groupName} 测速完成` : `${groupName} delay test done`, 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setTestingGroup(null);
    }
  };

  const renderGroupNodes = (group: ProxyItem) => {
    const q = search.trim().toLowerCase();
    let names = (group.all ?? []).filter((n) => !q || n.toLowerCase().includes(q));
    if (hideUnavailable) {
      names = names.filter((n) => {
        const d = getLatestDelay(proxiesMap[n]);
        return d === null || d > 0;
      });
    }
    const folded = foldRelayNodes(names);

    if (sortMode === 'name-asc') {
      folded.sort((a, b) => a.base.localeCompare(b.base));
    } else if (sortMode === 'latency-asc' || sortMode === 'latency-desc') {
      const dir = sortMode === 'latency-asc' ? 1 : -1;
      folded.sort((a, b) => {
        const da = getLatestDelay(proxiesMap[a.primary]);
        const db = getLatestDelay(proxiesMap[b.primary]);
        const va = da && da > 0 ? da : 999999;
        const vb = db && db > 0 ? db : 999999;
        return (va - vb) * dir;
      });
    }

    return (
      <div className={`proxies-nodes-grid ${density === 'minimal' ? 'minimal' : ''}`}>
        {folded.map((bucket) => {
          const isSelected = bucket.variants.some((v) => v.name === group.now);
          const activeVariant = bucket.variants.find((v) => v.name === group.now)?.name ?? bucket.primary;
          const nodeItem = proxiesMap[activeVariant];
          const delay = getLatestDelay(nodeItem);
          const dialerInfo = dialersMap[activeVariant];
          const hasVariants = bucket.variants.length > 1;

          return (
            <div
              key={bucket.key}
              className={`proxies-node-card ${density} ${isSelected ? 'selected' : ''}`}
              role="button"
              tabIndex={0}
              onClick={(e) => {
                if (hasVariants) {
                  setPopover({
                    group: group.name,
                    x: Math.min(window.innerWidth - 320, e.clientX),
                    y: Math.min(window.innerHeight - 280, e.clientY),
                    variants: bucket.variants,
                  });
                } else {
                  void handleSelect(group.name, bucket.primary);
                }
              }}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  void handleSelect(group.name, bucket.primary);
                }
              }}
            >
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6, width: '100%' }}>
                <span style={{ fontWeight: 600, fontSize: 13, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                  {bucket.base}
                </span>
                {hasVariants && <Badge tone="accent">{bucket.variants.length}</Badge>}
              </div>

              {density !== 'minimal' && (
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 6, flexWrap: 'wrap' }}>
                  <div style={{ display: 'flex', gap: 4, alignItems: 'center', flexWrap: 'wrap' }}>
                    <span style={{ fontSize: 11, color: 'var(--text-muted)' }}>
                      {nodeItem?.type || 'Node'}
                    </span>
                    {dialerInfo && (
                      <button
                        type="button"
                        className="m-badge"
                        style={{ border: 'none', cursor: 'pointer' }}
                        onClick={(e) => {
                          e.stopPropagation();
                          setDialerModalTarget(activeVariant);
                        }}
                        title={isZh ? '修改前置跳板' : 'Configure dialer'}
                      >
                        <ArrowRightLeft size={10} />
                        {dialerInfo.now}
                      </button>
                    )}
                  </div>
                  <button
                    type="button"
                    className="proxies-latency-pill tabular"
                    style={{ border: 'none', color: delayColor(delay) }}
                    onClick={(e) => {
                      e.stopPropagation();
                      void handleTestNode(activeVariant);
                    }}
                  >
                    {testingNode === activeVariant
                      ? '...'
                      : delay === null
                        ? '--'
                        : delay > 0
                          ? `${delay} ms`
                          : 'ERR'}
                  </button>
                </div>
              )}

              {density === 'minimal' && (
                <span className="tabular" style={{ fontSize: 11, fontWeight: 700, color: delayColor(delay) }}>
                  {delay !== null && delay > 0 ? `${delay}ms` : '--'}
                </span>
              )}
            </div>
          );
        })}
      </div>
    );
  };

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState
            icon={<Globe size={32} />}
            title={isZh ? '内核未运行' : 'Core is stopped'}
            hint={isZh ? '请先在概览页启动 calibox-core 内核' : 'Start calibox-core in Overview first'}
          />
        </Card>
      </div>
    );
  }

  const currentGroupObj = visibleGroups.find((g) => g.name === activeGroup);

  return (
    <div className="app-page-inner" style={{ paddingBottom: 72 }}>
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <Segmented
          value={subView}
          onChange={setSubView}
          options={[
            { value: 'groups', label: isZh ? '策略组' : 'Groups' },
            { value: 'dialers', label: isZh ? '前置跳板 (Dialers)' : 'Dialers' },
          ]}
        />
        {subView === 'groups' && (
          <div className="toolbar-row">
            <input
              className="m-input"
              data-search-input="true"
              style={{ width: 180 }}
              placeholder={isZh ? '筛选节点...' : 'Filter nodes...'}
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
            <select value={sortMode} onChange={(e) => setSortMode(e.target.value as SortMode)}>
              <option value="default">{isZh ? '默认排序' : 'Default'}</option>
              <option value="latency-asc">{isZh ? '延迟从低到高' : 'Latency ↑'}</option>
              <option value="latency-desc">{isZh ? '延迟从高到低' : 'Latency ↓'}</option>
              <option value="name-asc">{isZh ? '名称 A-Z' : 'Name A-Z'}</option>
            </select>
            <select value={density} onChange={(e) => setDensity(e.target.value as Density)}>
              <option value="comfortable">{isZh ? '宽松' : 'Comfortable'}</option>
              <option value="standard">{isZh ? '标准' : 'Standard'}</option>
              <option value="minimal">{isZh ? '紧凑' : 'Minimal'}</option>
            </select>
            <Segmented
              value={layout}
              onChange={setLayout}
              options={[
                { value: 'tab', label: 'Tab' },
                { value: 'list', label: 'List' },
              ]}
            />
            <Button
              size="sm"
              variant={hideUnavailable ? 'tonal' : 'outline'}
              onClick={() => setHideUnavailable((v) => !v)}
            >
              {isZh ? '隐藏不可用' : 'Hide Err'}
            </Button>
            <Button size="icon" variant="outline" onClick={() => void loadAll()}>
              <RefreshCw size={14} />
            </Button>
          </div>
        )}
      </div>

      {subView === 'dialers' ? (
        <DialersPanel />
      ) : (
        <>
          {drawers.length > 0 && (
            <div className="proxies-tab-strip">
              {drawers.map((d) => (
                <button
                  key={d}
                  type="button"
                  className={`proxies-tab-btn ${activeDrawer === d ? 'active' : ''}`}
                  onClick={() => setActiveDrawer(d)}
                >
                  {d}
                </button>
              ))}
            </div>
          )}

          {layout === 'tab' ? (
            <>
              <div className="proxies-tab-strip">
                {visibleGroups.map((g) => (
                  <button
                    key={g.name}
                    type="button"
                    className={`proxies-tab-btn ${activeGroup === g.name ? 'active' : ''}`}
                    onClick={() => setActiveGroup(g.name)}
                  >
                    <span>{parseGroupName(g.name).displayName}</span>
                    {g.now && <Badge>{g.now}</Badge>}
                  </button>
                ))}
              </div>
              {currentGroupObj && (
                <Card>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12, flexWrap: 'wrap', gap: 8 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <strong style={{ fontSize: 15 }}>{currentGroupObj.name}</strong>
                      <Badge>{currentGroupObj.type}</Badge>
                      {currentGroupObj.now && <Badge tone="accent">{currentGroupObj.now}</Badge>}
                      {currentGroupObj.fixed && (
                        <Button size="sm" variant="tonal" onClick={() => void handleUnpin(currentGroupObj.name)}>
                          <PinOff size={12} />
                          {isZh ? '取消固定' : 'Unpin'}
                        </Button>
                      )}
                    </div>
                    <Button size="sm" variant="tonal" disabled={testingGroup === currentGroupObj.name} onClick={() => void handleTestGroup(currentGroupObj.name)}>
                      <Zap size={13} />
                      {testingGroup === currentGroupObj.name ? '...' : (isZh ? '全组测速' : 'Test Group')}
                    </Button>
                  </div>
                  {renderGroupNodes(currentGroupObj)}
                </Card>
              )}
            </>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              {visibleGroups.map((g) => (
                <Card key={g.name}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                      <strong>{g.name}</strong>
                      <Badge>{g.type}</Badge>
                      {g.now && <Badge tone="accent">{g.now}</Badge>}
                      {g.fixed && (
                        <Button size="sm" variant="tonal" onClick={() => void handleUnpin(g.name)}>
                          <PinOff size={12} />
                          {isZh ? '取消固定' : 'Unpin'}
                        </Button>
                      )}
                    </div>
                    <Button size="sm" variant="tonal" disabled={testingGroup === g.name} onClick={() => void handleTestGroup(g.name)}>
                      <Gauge size={13} />
                      {testingGroup === g.name ? '...' : (isZh ? '测速' : 'Test')}
                    </Button>
                  </div>
                  {renderGroupNodes(g)}
                </Card>
              ))}
            </div>
          )}

          {currentGroupObj && (
            <div className="proxies-fab-dock">
              <button
                type="button"
                className="proxies-fab-main"
                disabled={testingGroup === currentGroupObj.name}
                onClick={() => void handleTestGroup(currentGroupObj.name)}
              >
                <Zap size={15} />
                {testingGroup === currentGroupObj.name ? (isZh ? '测速中...' : 'Testing...') : (isZh ? '测速当前组' : 'Test Delay')}
              </button>
            </div>
          )}
        </>
      )}

      {popover && (
        <>
          <div style={{ position: 'fixed', inset: 0, zIndex: 65 }} onClick={() => setPopover(null)} />
          <div className="proxies-variant-popover" style={{ left: popover.x, top: popover.y }}>
            <div style={{ fontSize: 11, color: 'var(--text-muted)', padding: '2px 6px' }}>
              {isZh ? '选择中转/标签变体' : 'Select relay variant'}
            </div>
            {popover.variants.map((v) => {
              const d = getLatestDelay(proxiesMap[v.name]);
              return (
                <button
                  key={v.name}
                  type="button"
                  className="m-btn m-btn-outline m-btn-sm"
                  style={{ justifyContent: 'space-between', width: '100%' }}
                  onClick={() => void handleSelect(popover.group, v.name)}
                >
                  <span>{v.tag ? `{${v.tag}}` : v.name}</span>
                  <span className="tabular" style={{ color: delayColor(d) }}>
                    {d && d > 0 ? `${d} ms` : '--'}
                  </span>
                </button>
              );
            })}
          </div>
        </>
      )}

      {dialerModalTarget && (
        <DialerModal
          outboundName={dialerModalTarget}
          onClose={() => setDialerModalTarget(null)}
          onUpdated={() => void loadAll()}
        />
      )}
    </div>
  );
}
