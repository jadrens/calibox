import { useAtomValue } from 'jotai';
import {
  ArrowRightLeft,
  ChevronLeft,
  ChevronRight,
  Globe,
  PinOff,
  RefreshCw,
  Zap,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, EmptyState, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify, outboundModeAtom } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import {
  delayColor,
  formatDelayText,
  formatProxyType,
  orderProxyGroups,
} from '~/utils/format';
import { foldRelayNodes, parseGroupName } from '~/utils/relayNames';
import { DialerModal, DialersPanel } from './DialersPanel';

type SubView = 'groups' | 'dialers';
type LayoutMode = 'tab' | 'list';
type Density = 'comfortable' | 'standard' | 'minimal';
type SortMode = 'default' | 'latency-asc' | 'latency-desc' | 'name-asc';

function getLatestDelay(item: ProxyItem | undefined): number | null {
  if (!item?.history?.length) return null;
  const last = item.history[item.history.length - 1];
  return typeof last.delay === 'number' ? last.delay : null;
}

export function ProxiesPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const outboundMode = useAtomValue(outboundModeAtom);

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

  const stripRef = useRef<HTMLDivElement | null>(null);
  const [canScrollLeft, setCanScrollLeft] = useState(false);
  const [canScrollRight, setCanScrollRight] = useState(false);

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

  const groups = useMemo(
    () => orderProxyGroups(proxiesMap, outboundMode),
    [proxiesMap, outboundMode],
  );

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

  const updateScrollIndicators = useCallback(() => {
    const el = stripRef.current;
    if (!el) return;
    setCanScrollLeft(el.scrollLeft > 4);
    setCanScrollRight(el.scrollLeft + el.clientWidth < el.scrollWidth - 4);
  }, []);

  useEffect(() => {
    updateScrollIndicators();
    const el = stripRef.current;
    if (!el) return;
    const ro = new ResizeObserver(updateScrollIndicators);
    ro.observe(el);
    return () => ro.disconnect();
  }, [visibleGroups, layout, subView, updateScrollIndicators]);

  const scrollGroupStrip = (dir: -1 | 1) => {
    stripRef.current?.scrollBy({ left: dir * 240, behavior: 'smooth' });
  };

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
      notify(isZh ? '已恢复自动选择' : 'Restored automatic selection', 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  };

  const handleTestNode = async (name: string) => {
    setTestingNode(name);
    try {
      const res = await caliboxApi.testProxyDelay(apiConfig, name);
      await loadAll();
      const d = res.delay ?? 0;
      notify(
        `${name}: ${formatDelayText(d, isZh)}`,
        d > 0 ? 'success' : 'error',
      );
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
      notify(isZh ? `${groupName} 测速完成` : `${groupName} delay test finished`, 'success');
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

    if (folded.length === 0) {
      return (
        <EmptyState
          title={isZh ? '没有匹配的节点' : 'No matching nodes'}
          hint={isZh ? '请调整筛选条件或取消隐藏超时节点。' : 'Adjust filters or show timed-out nodes.'}
        />
      );
    }

    return (
      <div className={`proxies-nodes-grid ${density === 'minimal' ? 'minimal' : ''}`}>
        {folded.map((bucket) => {
          const isSelected = bucket.variants.some((v) => v.name === group.now);
          const activeVariant =
            bucket.variants.find((v) => v.name === group.now)?.name ?? bucket.primary;
          const nodeItem = proxiesMap[activeVariant];
          const delay = getLatestDelay(nodeItem);
          const dialerInfo = dialersMap[activeVariant];
          const hasVariants = bucket.variants.length > 1;
          const canSelect = group.type !== 'LoadBalance';

          return (
            <div
              key={bucket.key}
              className={`proxies-node-card ${density} ${isSelected ? 'selected' : ''}`}
              role="button"
              tabIndex={0}
              aria-pressed={isSelected}
              onClick={(e) => {
                if (!canSelect) return;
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
                if (!canSelect) return;
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  void handleSelect(group.name, bucket.primary);
                }
              }}
            >
              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  alignItems: 'center',
                  gap: 6,
                  width: '100%',
                  minWidth: 0,
                }}
              >
                <span
                  title={bucket.base}
                  style={{
                    fontWeight: 600,
                    fontSize: 13,
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                  }}
                >
                  {bucket.base}
                </span>
                {hasVariants && <Badge>{bucket.variants.length}</Badge>}
              </div>

              {density !== 'minimal' ? (
                <div
                  style={{
                    display: 'flex',
                    justifyContent: 'space-between',
                    alignItems: 'center',
                    gap: 6,
                  }}
                >
                  <div style={{ display: 'flex', gap: 4, alignItems: 'center', minWidth: 0, flexWrap: 'wrap' }}>
                    <span style={{ fontSize: 11.5, color: 'var(--text-muted)' }}>
                      {formatProxyType(nodeItem?.type, isZh)}
                    </span>
                    {dialerInfo && (
                      <button
                        type="button"
                        className="m-btn m-btn-sm m-btn-ghost"
                        style={{ padding: '2px 6px', fontSize: 11 }}
                        onClick={(e) => {
                          e.stopPropagation();
                          setDialerModalTarget(activeVariant);
                        }}
                        title={isZh ? '设置前置代理' : 'Configure dialer'}
                        aria-label={isZh ? `设置 ${activeVariant} 的前置代理` : `Configure dialer for ${activeVariant}`}
                      >
                        <ArrowRightLeft size={10} />
                        <span>{dialerInfo.now}</span>
                      </button>
                    )}
                  </div>
                  <button
                    type="button"
                    className="proxies-latency-btn"
                    style={{ color: delayColor(delay) }}
                    title={isZh ? '点击单独测速' : 'Test node latency'}
                    aria-label={isZh ? `测试 ${activeVariant} 延迟` : `Test latency for ${activeVariant}`}
                    onClick={(e) => {
                      e.stopPropagation();
                      void handleTestNode(activeVariant);
                    }}
                  >
                    {testingNode === activeVariant ? '…' : formatDelayText(delay, isZh)}
                  </button>
                </div>
              ) : (
                <button
                  type="button"
                  className="proxies-latency-btn"
                  style={{ color: delayColor(delay) }}
                  title={isZh ? '点击单独测速' : 'Test node latency'}
                  aria-label={isZh ? `测试 ${activeVariant} 延迟` : `Test latency for ${activeVariant}`}
                  onClick={(e) => {
                    e.stopPropagation();
                    void handleTestNode(activeVariant);
                  }}
                >
                  {testingNode === activeVariant ? '…' : formatDelayText(delay, isZh)}
                </button>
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
            icon={<Globe size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后即可在此切换策略组与测试节点延迟。' : 'Start the core in Overview to switch groups and test latency.'}
          />
        </Card>
      </div>
    );
  }

  const currentGroupObj = visibleGroups.find((g) => g.name === activeGroup);

  return (
    <div className="app-page-inner">
      {/* Compact toolbar: max 2 clean rows even at 860x620 */}
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          flexWrap: 'wrap',
        }}
      >
        <Segmented
          value={subView}
          ariaLabel={isZh ? '代理视图切换' : 'Proxies view'}
          onChange={setSubView}
          options={[
            { value: 'groups', label: isZh ? '策略组' : 'Policy Groups' },
            { value: 'dialers', label: isZh ? '前置代理' : 'Dialers' },
          ]}
        />
        {subView === 'groups' && (
          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <Segmented
              value={layout}
              ariaLabel={isZh ? '布局切换' : 'Layout mode'}
              onChange={setLayout}
              options={[
                { value: 'tab', label: isZh ? '标签页' : 'Tabs' },
                { value: 'list', label: isZh ? '列表' : 'List' },
              ]}
            />
            <Button
              size="icon"
              variant="outline"
              title={isZh ? '刷新节点状态' : 'Refresh proxies'}
              aria-label={isZh ? '刷新节点状态' : 'Refresh proxies'}
              onClick={() => void loadAll()}
            >
              <RefreshCw size={14} />
            </Button>
          </div>
        )}
      </div>

      {subView === 'groups' && (
        <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'nowrap' }}>
          <input
            className="m-input"
            data-search-input="true"
            style={{ flex: '1 1 140px', minWidth: 120, maxWidth: 260 }}
            placeholder={isZh ? '筛选节点…' : 'Filter nodes...'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          <select
            aria-label={isZh ? '节点排序方式' : 'Sort nodes'}
            value={sortMode}
            onChange={(e) => setSortMode(e.target.value as SortMode)}
          >
            <option value="default">{isZh ? '默认顺序' : 'Default Order'}</option>
            <option value="latency-asc">{isZh ? '延迟从低到高' : 'Lowest Latency'}</option>
            <option value="latency-desc">{isZh ? '延迟从高到低' : 'Highest Latency'}</option>
            <option value="name-asc">{isZh ? '按名称排序' : 'Name A–Z'}</option>
          </select>
          <select
            aria-label={isZh ? '卡片密度' : 'Card density'}
            value={density}
            onChange={(e) => setDensity(e.target.value as Density)}
          >
            <option value="comfortable">{isZh ? '宽松' : 'Comfortable'}</option>
            <option value="standard">{isZh ? '标准' : 'Standard'}</option>
            <option value="minimal">{isZh ? '紧凑' : 'Compact'}</option>
          </select>
          <Button
            size="sm"
            variant="outline"
            style={
              hideUnavailable
                ? { background: 'var(--accent-soft)', color: 'var(--on-accent-soft)', borderColor: 'var(--accent)' }
                : undefined
            }
            aria-pressed={hideUnavailable}
            onClick={() => setHideUnavailable((v) => !v)}
          >
            {isZh ? '隐藏超时' : 'Hide Failed'}
          </Button>
        </div>
      )}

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
              <div className="proxies-strip-shell">
                {canScrollLeft && (
                  <Button
                    size="icon"
                    variant="outline"
                    title={isZh ? '向左滚动策略组' : 'Scroll groups left'}
                    aria-label={isZh ? '向左滚动策略组' : 'Scroll groups left'}
                    onClick={() => scrollGroupStrip(-1)}
                  >
                    <ChevronLeft size={15} />
                  </Button>
                )}
                <div
                  ref={stripRef}
                  onScroll={updateScrollIndicators}
                  className={`proxies-tab-strip ${canScrollRight ? 'proxies-strip-fade-right' : ''}`}
                  role="tablist"
                  aria-label={isZh ? '策略组列表' : 'Policy groups'}
                >
                  {visibleGroups.map((g) => (
                    <button
                      key={g.name}
                      type="button"
                      role="tab"
                      aria-selected={activeGroup === g.name}
                      className={`proxies-tab-btn ${activeGroup === g.name ? 'active' : ''}`}
                      onClick={() => setActiveGroup(g.name)}
                    >
                      <span>{parseGroupName(g.name).displayName}</span>
                      {g.now && <Badge>{g.now}</Badge>}
                    </button>
                  ))}
                </div>
                {canScrollRight && (
                  <Button
                    size="icon"
                    variant="outline"
                    title={isZh ? '向右查看更多策略组' : 'Scroll for more groups'}
                    aria-label={isZh ? '向右查看更多策略组' : 'Scroll for more groups'}
                    onClick={() => scrollGroupStrip(1)}
                  >
                    <ChevronRight size={15} />
                  </Button>
                )}
              </div>

              {currentGroupObj && (
                <Card>
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      marginBottom: 12,
                      flexWrap: 'wrap',
                      gap: 8,
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <strong style={{ fontSize: 15 }}>
                        {parseGroupName(currentGroupObj.name).displayName}
                      </strong>
                      <Badge>{formatProxyType(currentGroupObj.type, isZh)}</Badge>
                      {currentGroupObj.now && <Badge>{currentGroupObj.now}</Badge>}
                      {currentGroupObj.fixed && (
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={() => void handleUnpin(currentGroupObj.name)}
                        >
                          <PinOff size={12} />
                          {isZh ? '取消固定' : 'Unpin'}
                        </Button>
                      )}
                    </div>
                    <Button
                      size="sm"
                      variant="primary"
                      disabled={testingGroup === currentGroupObj.name}
                      onClick={() => void handleTestGroup(currentGroupObj.name)}
                    >
                      <Zap size={13} />
                      {testingGroup === currentGroupObj.name
                        ? isZh
                          ? '测速中…'
                          : 'Testing...'
                        : isZh
                          ? '全组测速'
                          : 'Test Group'}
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
                  <div
                    style={{
                      display: 'flex',
                      justifyContent: 'space-between',
                      alignItems: 'center',
                      marginBottom: 12,
                      flexWrap: 'wrap',
                      gap: 8,
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <strong>{parseGroupName(g.name).displayName}</strong>
                      <Badge>{formatProxyType(g.type, isZh)}</Badge>
                      {g.now && <Badge>{g.now}</Badge>}
                      {g.fixed && (
                        <Button size="sm" variant="outline" onClick={() => void handleUnpin(g.name)}>
                          <PinOff size={12} />
                          {isZh ? '取消固定' : 'Unpin'}
                        </Button>
                      )}
                    </div>
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={testingGroup === g.name}
                      onClick={() => void handleTestGroup(g.name)}
                    >
                      <Zap size={13} />
                      {testingGroup === g.name
                        ? isZh
                          ? '测速中…'
                          : 'Testing...'
                        : isZh
                          ? '全组测速'
                          : 'Test Group'}
                    </Button>
                  </div>
                  {renderGroupNodes(g)}
                </Card>
              ))}
            </div>
          )}
        </>
      )}

      {popover && (
        <>
          <div style={{ position: 'fixed', inset: 0, zIndex: 70 }} onClick={() => setPopover(null)} />
          <div className="proxies-variant-popover" style={{ left: popover.x, top: popover.y }}>
            <div style={{ fontSize: 11.5, color: 'var(--text-muted)', padding: '2px 6px' }}>
              {isZh ? '选择线路变体' : 'Select relay variant'}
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
                  <span>{v.tag ? `${v.tag}` : v.name}</span>
                  <span className="tabular" style={{ color: delayColor(d) }}>
                    {formatDelayText(d, isZh)}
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
