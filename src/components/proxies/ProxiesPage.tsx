import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Activity,
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  Crosshair,
  Eye,
  EyeOff,
  Folder,
  Gauge,
  Layers,
  LayoutGrid,
  List,
  PanelTop,
  RefreshCw,
  Rows3,
  Search,
  Server,
  Zap,
} from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import {
  Badge,
  BrandIcon,
  Button,
  Card,
  SegmentedControl,
  matchBrandKey,
} from '~/components/shared';
import { useI18n } from '~/i18n';
import { formatBytes } from '~/modules/overview/utils';
import { useProxiesData } from '~/modules/proxies/hooks';
import { groupRelayVariants, parseRelayName } from '~/modules/proxies/relayNames';
import {
  AUTO_BADGE_GROUP_TYPES,
  PROVIDERS_TAB_KEY,
  SELECTABLE_GROUP_TYPES,
  NO_LATENCY_TYPES,
  filterGroupEntries,
  getNodeDelay,
  matchesSegments,
  resolveActiveTabSelection,
  resolveLeafNode,
} from '~/modules/proxies/utils';
import { appSettingsAtom, coreStatusAtom } from '~/store/app';
import {
  activeDrawerGroupMapAtom,
  activeProxyTabKeyAtom,
  expandedProxyKeysAtom,
  searchCollapsedKeysAtom,
} from '~/store/proxies';
import type { ProxyCardDensity, ProxyLayoutMode, ProxyViewMode } from '~/types/ipc';
import type { ProxyNode } from '~/types/mihomo';

interface PopoverState {
  groupName: string;
  baseName: string;
  variants: string[];
  x: number;
  y: number;
}

function delayColor(delay: number): string {
  if (delay <= 0) return 'var(--danger)';
  if (delay <= 150) return 'var(--success)';
  if (delay <= 400) return 'var(--warning)';
  return 'var(--danger)';
}

export function ProxiesPage() {
  const { t, lang } = useI18n();
  const [settings, setSettings] = useAtom(appSettingsAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const {
    proxies,
    providers,
    groupEntries,
    landingBases,
    loading,
    loadError,
    search,
    setSearch,
    segments,
    filtering,
    sortMode,
    setSortMode,
    hideDead,
    setHideDead,
    isExpanded,
    toggleExpanded,
    filterAndSortMembers,
    testedDelays,
    testingNodes,
    testingGroups,
    updatingProviders,
    healthcheckingProviders,
    load,
    selectNode,
    testNodeDelay,
    testGroupDelay,
    updateProvider,
    healthcheckProvider,
    updateAllProviders,
  } = useProxiesData();

  const [popover, setPopover] = useState<PopoverState | null>(null);
  const [highlightedKey, setHighlightedKey] = useState<string | null>(null);
  const highlightTimerRef = useRef<number | null>(null);
  const setExpandedKeys = useSetAtom(expandedProxyKeysAtom);
  const setSearchCollapsed = useSetAtom(searchCollapsedKeysAtom);
  const [activeTabKey, setActiveTabKey] = useAtom(activeProxyTabKeyAtom);
  const [drawerGroupMap, setDrawerGroupMap] = useAtom(activeDrawerGroupMapAtom);

  const viewMode: ProxyViewMode = settings.proxyViewMode ?? 'tab';
  const cardDensity: ProxyCardDensity = settings.proxyCardDensity ?? 'standard';

  useEffect(() => {
    const onRefresh = () => {
      void load();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => window.removeEventListener('calibox:refresh', onRefresh);
  }, [load]);

  useEffect(() => {
    return () => {
      if (highlightTimerRef.current !== null) {
        window.clearTimeout(highlightTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    if (!popover) return;
    const close = () => setPopover(null);
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') setPopover(null);
    };
    window.addEventListener('click', close);
    window.addEventListener('keydown', onKeyDown);
    return () => {
      window.removeEventListener('click', close);
      window.removeEventListener('keydown', onKeyDown);
    };
  }, [popover]);

  const updateSettingsField = (patch: Partial<typeof settings>) => {
    const updated = { ...settings, ...patch };
    setSettings(updated);
    void tauriApi.updateAppSettings(updated).catch(() => {});
  };

  const cycleSort = () => {
    const next = sortMode === 'natural' ? 'name' : sortMode === 'name' ? 'latency' : 'natural';
    setSortMode(next);
  };

  const cycleLayout = () => {
    const next: ProxyLayoutMode =
      settings.proxyLayout === 'auto'
        ? 'list'
        : settings.proxyLayout === 'list'
          ? 'grid'
          : 'auto';
    updateSettingsField({ proxyLayout: next });
  };

  const cycleDensity = () => {
    const next: ProxyCardDensity =
      cardDensity === 'comfortable'
        ? 'standard'
        : cardDensity === 'standard'
          ? 'minimal'
          : 'comfortable';
    updateSettingsField({ proxyCardDensity: next });
  };

  const autoMinWidth =
    cardDensity === 'comfortable' ? 220 : cardDensity === 'minimal' ? 162 : 192;

  const gridTemplateColumns =
    settings.proxyLayout === 'list'
      ? '1fr'
      : settings.proxyLayout === 'grid'
        ? 'repeat(2, minmax(0, 1fr))'
        : `repeat(auto-fill, minmax(${autoMinWidth}px, 1fr))`;

  const visibleEntries = useMemo(
    () =>
      filterGroupEntries(groupEntries, proxies, segments, (groupName, raw, filterBySeg) =>
        filterAndSortMembers(groupName, raw, filterBySeg)
      ),
    [groupEntries, proxies, segments, filterAndSortMembers]
  );

  const visibleProviders = useMemo(
    () =>
      providers.filter((provider) => {
        if (!filtering) return true;
        if (matchesSegments(provider.name, segments)) return true;
        return (
          filterAndSortMembers(
            null,
            provider.proxies.map((p) => p.name),
            true
          ).length > 0
        );
      }),
    [providers, filtering, segments, filterAndSortMembers]
  );

  const tabSelection = useMemo(
    () =>
      resolveActiveTabSelection(
        visibleEntries,
        visibleProviders.length > 0,
        activeTabKey,
        drawerGroupMap
      ),
    [visibleEntries, visibleProviders.length, activeTabKey, drawerGroupMap]
  );

  const computeVisibleGroupNodes = useCallback(
    (groupName: string, filterBySegments: boolean) => {
      const group = proxies[groupName];
      if (!group?.all) {
        return {
          group: undefined,
          visibleNodes: [] as string[],
          variantMap: new Map<string, string[]>(),
          selectable: false,
          targetBaseOrNode: '',
        };
      }
      const selectable = SELECTABLE_GROUP_TYPES.has(group.type);
      const members = filterAndSortMembers(groupName, group.all, filterBySegments);
      const variantMap = settings.foldRelays
        ? groupRelayVariants(members)
        : new Map<string, string[]>();
      const foldedVariantSet = new Set<string>();
      for (const list of variantMap.values()) {
        for (const v of list) foldedVariantSet.add(v);
      }
      const memberSet = new Set(members);
      const insertedBases = new Set<string>();
      const visibleNodes: string[] = [];
      for (const name of members) {
        if (foldedVariantSet.has(name)) {
          const parsed = parseRelayName(name);
          if (parsed && !memberSet.has(parsed.base) && !insertedBases.has(parsed.base)) {
            insertedBases.add(parsed.base);
            visibleNodes.push(parsed.base);
          }
          continue;
        }
        const variants = variantMap.get(name) ?? [];
        if (!settings.allowDirectLanding && landingBases.has(name) && variants.length === 0) {
          continue;
        }
        visibleNodes.push(name);
      }

      const currentNow = group.now ?? '';
      const parsedNow = currentNow ? parseRelayName(currentNow) : null;
      const targetBaseOrNode = currentNow
        ? visibleNodes.includes(currentNow)
          ? currentNow
          : parsedNow && visibleNodes.includes(parsedNow.base)
            ? parsedNow.base
            : currentNow
        : '';

      return {
        group,
        visibleNodes,
        variantMap,
        selectable,
        targetBaseOrNode,
      };
    },
    [proxies, filterAndSortMembers, settings.foldRelays, settings.allowDirectLanding, landingBases]
  );

  const renderNodeCard = (
    groupName: string | null,
    nodeName: string,
    variants: string[],
    groupNow?: string,
    selectable = false
  ) => {
    const hasBase = Boolean(proxies[nodeName]);
    const isLandingBase = landingBases.has(nodeName);
    const hasVariants = variants.length > 0;
    const isSelected =
      groupNow === nodeName || (hasVariants && variants.includes(groupNow ?? ''));
    const selectedVariant = variants.find((v) => v === groupNow);
    const targetNode = selectedVariant ?? (hasBase ? nodeName : (variants[0] ?? nodeName));
    const node: ProxyNode | undefined = proxies[targetNode];
    const displayName =
      selectedVariant && hasVariants
        ? `${nodeName} {${parseRelayName(selectedVariant)?.tag ?? ''}}`
        : nodeName;

    const leaf = resolveLeafNode(proxies, targetNode);
    const delay = getNodeDelay(proxies, testedDelays, targetNode);
    const isTesting = Boolean(testingNodes[leaf]);
    const canTest = Boolean(proxies[leaf] && !NO_LATENCY_TYPES.has(proxies[leaf].type));
    const nodeKey = `${groupName ?? 'provider'}:${nodeName}`;
    const isHighlighted = highlightedKey === nodeKey;
    const hasMatchedBrand = cardDensity === 'comfortable' && matchBrandKey(displayName) !== null;

    const handleCardClick = (ev: React.MouseEvent<HTMLButtonElement>) => {
      if (!selectable || !groupName) return;
      if (hasVariants) {
        ev.stopPropagation();
        const rect = ev.currentTarget.getBoundingClientRect();
        setPopover({
          groupName,
          baseName: nodeName,
          variants,
          x: Math.max(8, Math.min(rect.left, window.innerWidth - 348)),
          y: Math.max(8, Math.min(rect.bottom + 6, window.innerHeight - 328)),
        });
        return;
      }
      if (!settings.allowDirectLanding && isLandingBase) return;
      selectNode(groupName, nodeName);
    };

    const delayText = isTesting
      ? '...'
      : delay > 0
        ? `${delay} ms`
        : delay === 0
          ? t('proxies.timeout')
          : '—';

    const delayTextColor = isTesting
      ? 'var(--accent)'
      : delay >= 0
        ? delayColor(delay)
        : 'var(--text-muted)';

    const densityClass =
      cardDensity === 'comfortable'
        ? 'proxies-node-comfortable'
        : cardDensity === 'minimal'
          ? 'proxies-node-minimal'
          : 'proxies-node-standard';

    return (
      <button
        key={nodeKey}
        type="button"
        data-proxy-group={groupName ?? undefined}
        data-proxy-node={nodeName}
        className={`proxies-node-card ${densityClass} ${isSelected ? 'selected' : ''}`}
        style={
          isHighlighted
            ? {
                boxShadow:
                  '0 0 0 2px var(--accent), 0 0 14px color-mix(in srgb, var(--accent) 40%, transparent)',
                borderColor: 'var(--accent)',
              }
            : undefined
        }
        onClick={handleCardClick}
        onContextMenu={(ev) => {
          ev.preventDefault();
          if (canTest) void testNodeDelay(targetNode);
        }}
      >
        {cardDensity === 'minimal' ? (
          <>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6, minWidth: 0, flex: 1 }}>
              <span
                style={{
                  fontWeight: 600,
                  fontSize: 12,
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
                title={displayName}
              >
                {displayName}
              </span>
              {hasVariants && (
                <Badge tone={isSelected ? 'accent' : 'neutral'}>
                  {hasBase ? '+' : ''}
                  {variants.length}
                </Badge>
              )}
            </div>
            {canTest && (
              <span
                role="button"
                tabIndex={0}
                className="tabular"
                style={{
                  fontSize: 11,
                  fontWeight: 700,
                  flexShrink: 0,
                  color: delayTextColor,
                }}
                onClick={(ev) => {
                  ev.stopPropagation();
                  void testNodeDelay(targetNode);
                }}
                onKeyDown={(ev) => {
                  if (ev.key === 'Enter' || ev.key === ' ') {
                    ev.preventDefault();
                    ev.stopPropagation();
                    void testNodeDelay(targetNode);
                  }
                }}
                title={t('proxies.testNode')}
              >
                {delayText}
              </span>
            )}
          </>
        ) : (
          <>
            <div
              style={{
                display: 'flex',
                alignItems: cardDensity === 'comfortable' ? 'flex-start' : 'center',
                justifyContent: 'space-between',
                gap: 6,
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', gap: 7, minWidth: 0, flex: 1 }}>
                {hasMatchedBrand && <BrandIcon name={displayName} size={16} />}
                <span
                  style={
                    cardDensity === 'comfortable'
                      ? {
                          fontWeight: 600,
                          fontSize: 13,
                          lineHeight: 1.35,
                          display: '-webkit-box',
                          WebkitLineClamp: 2,
                          WebkitBoxOrient: 'vertical',
                          overflow: 'hidden',
                        }
                      : {
                          fontWeight: 600,
                          fontSize: 13,
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          whiteSpace: 'nowrap',
                        }
                  }
                  title={displayName}
                >
                  {displayName}
                </span>
              </div>
              {hasVariants && (
                <Badge tone={isSelected ? 'accent' : 'neutral'}>
                  {hasBase ? '+' : ''}
                  {variants.length}
                </Badge>
              )}
            </div>
            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                fontSize: 11,
                color: isSelected ? 'var(--on-accent-soft)' : 'var(--text-muted)',
              }}
            >
              <span style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
                <span>{node?.type ?? t('proxies.unknown', 'Unknown')}</span>
                {node?.udp === true && !node?.all && <Badge tone="neutral">UDP</Badge>}
              </span>
              {canTest && (
                <span
                  role="button"
                  tabIndex={0}
                  className="proxies-latency-pill tabular"
                  style={{ color: delayTextColor }}
                  onClick={(ev) => {
                    ev.stopPropagation();
                    void testNodeDelay(targetNode);
                  }}
                  onKeyDown={(ev) => {
                    if (ev.key === 'Enter' || ev.key === ' ') {
                      ev.preventDefault();
                      ev.stopPropagation();
                      void testNodeDelay(targetNode);
                    }
                  }}
                  title={t('proxies.testNode')}
                >
                  {delayText}
                </span>
              )}
            </div>
          </>
        )}
      </button>
    );
  };

  const locateNode = (groupName: string, targetNode: string, drawerKey?: string) => {
    if (viewMode === 'tab') {
      if (drawerKey) {
        setActiveTabKey(drawerKey);
        setDrawerGroupMap((prev) => ({ ...prev, [drawerKey]: groupName }));
      } else {
        setActiveTabKey(groupName);
      }
    } else {
      setExpandedKeys((prev) => ({
        ...prev,
        ...(drawerKey ? { [drawerKey]: true } : {}),
        [groupName]: true,
      }));
      if (filtering) {
        setSearchCollapsed((prev) => ({
          ...prev,
          ...(drawerKey ? { [drawerKey]: false } : {}),
          [groupName]: false,
        }));
      }
    }
    window.requestAnimationFrame(() => {
      window.setTimeout(() => {
        const selector = `[data-proxy-group="${CSS.escape(groupName)}"][data-proxy-node="${CSS.escape(targetNode)}"]`;
        const el = document.querySelector<HTMLElement>(selector);
        if (!el) return;
        el.scrollIntoView({ behavior: 'smooth', block: 'center' });
        const nextKey = `${groupName}:${targetNode}`;
        setHighlightedKey(nextKey);
        if (highlightTimerRef.current !== null) {
          window.clearTimeout(highlightTimerRef.current);
        }
        highlightTimerRef.current = window.setTimeout(() => {
          setHighlightedKey((prev) => (prev === nextKey ? null : prev));
          highlightTimerRef.current = null;
        }, 1200);
      }, 45);
    });
  };

  const renderGroupAccordion = (groupName: string, displayLabel: string, drawerKey?: string) => {
    const nameMatched = matchesSegments(groupName, segments);
    const { group, visibleNodes, variantMap, selectable, targetBaseOrNode } =
      computeVisibleGroupNodes(groupName, !nameMatched);
    if (!group) return null;
    if (filtering && !nameMatched && visibleNodes.length === 0) return null;

    const nested = Boolean(drawerKey);
    const open = isExpanded(groupName);
    const isTesting = Boolean(testingGroups[groupName]);
    const currentNow = group.now ?? '';

    return (
      <div
        key={groupName}
        className="proxies-group-card"
        style={nested ? { marginLeft: 16 } : undefined}
      >
        <div
          role="button"
          tabIndex={0}
          aria-expanded={open}
          className="proxies-group-header"
          onClick={() => toggleExpanded(groupName)}
          onKeyDown={(ev) => {
            if (ev.key === 'Enter' || ev.key === ' ') {
              ev.preventDefault();
              toggleExpanded(groupName);
            }
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
            <div className="m-card-icon">
              <BrandIcon name={groupName} size={18} />
            </div>
            <div style={{ minWidth: 0 }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                <span style={{ fontWeight: 700, fontSize: 14 }}>{displayLabel}</span>
                {AUTO_BADGE_GROUP_TYPES.has(group.type) && (
                  <Badge tone="neutral">{group.type}</Badge>
                )}
                <Badge tone="neutral">
                  {t('proxies.nodesCount', undefined, { count: visibleNodes.length })}
                </Badge>
              </div>
              {group.now && (
                <div
                  style={{
                    fontSize: 12,
                    color: 'var(--text-muted)',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: 'nowrap',
                  }}
                >
                  {group.now}
                </div>
              )}
            </div>
          </div>

          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            {currentNow && (
              <Button
                size="icon"
                variant="outline"
                title={t('proxies.locate', 'Locate Selected')}
                aria-label={t('proxies.locate', 'Locate Selected')}
                onClick={(ev) => {
                  ev.stopPropagation();
                  locateNode(groupName, targetBaseOrNode, drawerKey);
                }}
              >
                <Crosshair size={15} />
              </Button>
            )}
            <Button
              size="icon"
              variant="outline"
              disabled={isTesting}
              title={t('proxies.testGroup')}
              aria-label={t('proxies.testGroup')}
              onClick={(ev) => {
                ev.stopPropagation();
                void testGroupDelay(groupName);
              }}
            >
              <Zap size={15} color={isTesting ? 'var(--accent)' : undefined} />
            </Button>
            {open ? <ChevronDown size={18} /> : <ChevronRight size={18} />}
          </div>
        </div>

        {open && (
          <div className="proxies-nodes-grid" style={{ gridTemplateColumns }}>
            {visibleNodes.map((nodeName) =>
              renderNodeCard(
                groupName,
                nodeName,
                variantMap.get(nodeName) ?? [],
                group.now,
                selectable
              )
            )}
          </div>
        )}
      </div>
    );
  };

  const renderProvidersSection = (alwaysExpanded: boolean) => {
    if (visibleProviders.length === 0) return null;
    const dateLocale = lang === 'zh' ? 'zh-CN' : 'en-US';
    return (
      <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 8,
            margin: '4px 4px 0',
          }}
        >
          <h3 style={{ margin: 0, fontSize: 13, color: 'var(--text-muted)' }}>
            {t('proxies.providers')}
          </h3>
          <Button
            size="sm"
            variant="outline"
            disabled={
              providers.length === 0 || Object.values(updatingProviders).some(Boolean)
            }
            onClick={() => void updateAllProviders()}
          >
            <RefreshCw size={13} />
            {t('proxies.updateAllProviders', 'Update All')}
          </Button>
        </div>
        {visibleProviders.map((provider) => {
          const pKey = `provider:${provider.name}`;
          const rawNames = provider.proxies.map((p) => p.name);
          const nameMatched = matchesSegments(provider.name, segments);
          const members = filterAndSortMembers(null, rawNames, !nameMatched);
          const open = alwaysExpanded || isExpanded(pKey);
          const sub = provider.subscriptionInfo;
          const used = (sub?.Upload ?? 0) + (sub?.Download ?? 0);
          const total = sub?.Total ?? 0;
          const pct = total > 0 ? Math.min(100, (used / total) * 100) : 0;
          const updating = Boolean(updatingProviders[provider.name]);
          const healthchecking = Boolean(healthcheckingProviders[provider.name]);

          return (
            <div key={pKey} className="proxies-group-card">
              <div
                role="button"
                tabIndex={0}
                aria-expanded={open}
                className="proxies-group-header"
                onClick={() => {
                  if (!alwaysExpanded) toggleExpanded(pKey);
                }}
                onKeyDown={(ev) => {
                  if (!alwaysExpanded && (ev.key === 'Enter' || ev.key === ' ')) {
                    ev.preventDefault();
                    toggleExpanded(pKey);
                  }
                }}
              >
                <div style={{ minWidth: 0, flex: 1 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                    <span style={{ fontWeight: 700, fontSize: 14 }}>{provider.name}</span>
                    <Badge>{provider.vehicleType}</Badge>
                    <Badge>
                      {t('proxies.nodesCount', undefined, { count: provider.proxies.length })}
                    </Badge>
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--text-muted)', marginTop: 3 }}>
                    {provider.updatedAt
                      ? new Date(provider.updatedAt).toLocaleString(dateLocale)
                      : ''}
                    {total > 0 && ` · ${formatBytes(used)} / ${formatBytes(total)}`}
                    {sub?.Expire
                      ? ` · ${t('proxies.expire', undefined, {
                          date: new Date(sub.Expire * 1000).toLocaleDateString(dateLocale),
                        })}`
                      : ''}
                  </div>
                  {total > 0 && (
                    <div
                      style={{
                        marginTop: 6,
                        height: 4,
                        borderRadius: 99,
                        background: 'var(--surface-2)',
                        overflow: 'hidden',
                        maxWidth: 320,
                      }}
                    >
                      <div
                        style={{
                          width: `${pct}%`,
                          height: '100%',
                          background: 'var(--accent)',
                        }}
                      />
                    </div>
                  )}
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                  <Button
                    size="icon"
                    variant="outline"
                    disabled={healthchecking}
                    title={t('proxies.healthcheck', 'Healthcheck')}
                    aria-label={t('proxies.healthcheck', 'Healthcheck')}
                    onClick={(ev) => {
                      ev.stopPropagation();
                      void healthcheckProvider(provider.name);
                    }}
                  >
                    <Activity
                      size={14}
                      color={healthchecking ? 'var(--accent)' : undefined}
                    />
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={updating}
                    onClick={(ev) => {
                      ev.stopPropagation();
                      void updateProvider(provider.name);
                    }}
                  >
                    <RefreshCw size={13} />
                    {t('proxies.updateProvider')}
                  </Button>
                  {!alwaysExpanded && (open ? <ChevronDown size={18} /> : <ChevronRight size={18} />)}
                </div>
              </div>
              {open && (
                <div className="proxies-nodes-grid" style={{ gridTemplateColumns }}>
                  {members.map((n) => renderNodeCard(null, n, [], undefined, false))}
                </div>
              )}
            </div>
          );
        })}
      </div>
    );
  };

  const visibleGroupKeys: string[] = [];
  const flatVisibleGroupNames: Array<{ name: string; drawerKey?: string }> = [];
  for (const entry of visibleEntries) {
    if (entry.kind === 'group') {
      visibleGroupKeys.push(entry.name);
      flatVisibleGroupNames.push({ name: entry.name });
    } else {
      visibleGroupKeys.push(entry.key);
      for (const m of entry.members) {
        visibleGroupKeys.push(m.name);
        flatVisibleGroupNames.push({ name: m.name, drawerKey: entry.key });
      }
    }
  }

  const allExpanded =
    visibleGroupKeys.length > 0 && visibleGroupKeys.every((key) => isExpanded(key));

  const toggleExpandAll = () => {
    if (visibleGroupKeys.length === 0) return;
    const nextOpen = !allExpanded;
    if (filtering) {
      setSearchCollapsed((prev) => {
        const next = { ...prev };
        for (const key of visibleGroupKeys) {
          next[key] = !nextOpen;
        }
        return next;
      });
    } else {
      setExpandedKeys((prev) => {
        const next = { ...prev };
        for (const key of visibleGroupKeys) {
          next[key] = nextOpen;
        }
        return next;
      });
    }
  };

  // Resolve target group for bottom-right Floating Action Dock
  const fabTarget: { groupName: string; drawerKey?: string } | null = (() => {
    if (viewMode === 'tab') {
      if (!tabSelection.activeGroupName) return null;
      return {
        groupName: tabSelection.activeGroupName,
        drawerKey: tabSelection.activeDrawer?.key,
      };
    }
    const picked =
      flatVisibleGroupNames.find((g) => isExpanded(g.name)) ?? flatVisibleGroupNames[0];
    return picked ? { groupName: picked.name, drawerKey: picked.drawerKey } : null;
  })();

  const fabGroupState = fabTarget ? computeVisibleGroupNodes(fabTarget.groupName, false) : null;
  const fabTesting = fabTarget ? Boolean(testingGroups[fabTarget.groupName]) : false;

  const isCoreStoppedEmpty =
    coreStatus.state !== 'running' && groupEntries.length === 0 && providers.length === 0;

  const activeTabGroupData =
    viewMode === 'tab' && tabSelection.activeGroupName
      ? (() => {
          const gName = tabSelection.activeGroupName;
          const nameMatched = matchesSegments(gName, segments);
          return {
            groupName: gName,
            ...computeVisibleGroupNodes(gName, !nameMatched),
          };
        })()
      : null;

  return (
    <div className="app-page-inner proxies-page-shell">
      {/* Toolbar */}
      <Card>
        <div className="proxies-toolbar">
          <div style={{ position: 'relative', flex: 1, minWidth: 200 }}>
            <Search
              size={15}
              style={{
                position: 'absolute',
                left: 11,
                top: '50%',
                transform: 'translateY(-50%)',
                color: 'var(--text-muted)',
              }}
            />
            <input
              type="text"
              data-search-input="true"
              className="m-input"
              style={{ paddingLeft: 32 }}
              value={search}
              onChange={(ev) => setSearch(ev.target.value)}
              placeholder={t('proxies.search')}
            />
          </div>

          <SegmentedControl<ProxyViewMode>
            value={viewMode}
            options={[
              { value: 'tab', label: t('proxies.viewTabs', 'Tabs') },
              { value: 'list', label: t('proxies.viewList', 'List') },
            ]}
            onChange={(nextMode) => updateSettingsField({ proxyViewMode: nextMode })}
          />

          <Button size="sm" variant="outline" onClick={cycleDensity}>
            {cardDensity === 'comfortable' ? (
              <PanelTop size={14} />
            ) : cardDensity === 'minimal' ? (
              <Rows3 size={14} />
            ) : (
              <Layers size={14} />
            )}
            {cardDensity === 'comfortable'
              ? t('proxies.densityComfortable', 'Comfortable')
              : cardDensity === 'minimal'
                ? t('proxies.densityMinimal', 'Minimal')
                : t('proxies.densityStandard', 'Standard')}
          </Button>

          <Button size="sm" variant="outline" onClick={cycleLayout}>
            {settings.proxyLayout === 'list' ? <List size={14} /> : <LayoutGrid size={14} />}
            {settings.proxyLayout === 'auto'
              ? t('proxies.layoutAuto')
              : settings.proxyLayout === 'list'
                ? t('proxies.layoutList')
                : t('proxies.layoutGrid')}
          </Button>

          <Button size="sm" variant="outline" onClick={cycleSort}>
            <Gauge size={14} />
            {sortMode === 'natural'
              ? t('proxies.sortNatural')
              : sortMode === 'name'
                ? t('proxies.sortName')
                : t('proxies.sortLatency')}
          </Button>

          <Button
            size="sm"
            variant={hideDead ? 'tonal' : 'outline'}
            onClick={() => setHideDead(!hideDead)}
          >
            {hideDead ? <EyeOff size={14} /> : <Eye size={14} />}
            {hideDead ? t('proxies.hideDead') : t('proxies.showDead')}
          </Button>

          {viewMode === 'list' && (
            <Button
              size="sm"
              variant="outline"
              disabled={visibleGroupKeys.length === 0}
              onClick={toggleExpandAll}
            >
              {allExpanded ? <ChevronsDownUp size={14} /> : <ChevronsUpDown size={14} />}
              {allExpanded
                ? t('proxies.collapseAll', 'Collapse All')
                : t('proxies.expandAll', 'Expand All')}
            </Button>
          )}

          <Button
            size="icon"
            variant="outline"
            disabled={loading}
            aria-label={t('overview.refresh')}
            title={t('overview.refresh')}
            onClick={() => void load()}
          >
            <RefreshCw size={14} />
          </Button>
        </div>
      </Card>

      {loadError && !isCoreStoppedEmpty && (
        <Card>
          <div style={{ color: 'var(--danger)', fontSize: 13 }}>{loadError}</div>
        </Card>
      )}

      {/* Main Content */}
      {isCoreStoppedEmpty ? (
        <Card>
          <div style={{ textAlign: 'center', padding: 24, color: 'var(--text-muted)' }}>
            {t(
              'proxies.stoppedHint',
              'Mihomo core is not running. Start the core on the Overview page to view and switch proxies.'
            )}
          </div>
        </Card>
      ) : loading && groupEntries.length === 0 && coreStatus.state === 'running' ? (
        <Card>
          <div style={{ textAlign: 'center', padding: 24, color: 'var(--text-muted)' }}>
            {t('common.loading', 'Loading...')}
          </div>
        </Card>
      ) : visibleEntries.length === 0 && visibleProviders.length === 0 && !loadError ? (
        <Card>
          <div style={{ textAlign: 'center', padding: 24, color: 'var(--text-muted)' }}>
            {filtering ? t('proxies.noMatches') : t('proxies.none')}
          </div>
        </Card>
      ) : viewMode === 'tab' ? (
        <div className="proxies-tab-shell">
          {/* Horizontal Group Tabs Strip */}
          <div
            className="proxies-tab-strip"
            role="tablist"
            onWheel={(ev) => {
              const el = ev.currentTarget;
              if (el.scrollWidth > el.clientWidth && Math.abs(ev.deltaY) > Math.abs(ev.deltaX)) {
                el.scrollLeft += ev.deltaY;
              }
            }}
          >
            {visibleEntries.map((entry) => {
              const isSelectedTab = tabSelection.tabKey === entry.key;
              if (entry.kind === 'group') {
                return (
                  <button
                    key={entry.key}
                    type="button"
                    role="tab"
                    aria-selected={isSelectedTab}
                    className={`proxies-tab-btn ${isSelectedTab ? 'active' : ''}`}
                    onClick={() => setActiveTabKey(entry.key)}
                  >
                    <BrandIcon name={entry.name} size={15} />
                    <span>{entry.label}</span>
                  </button>
                );
              }
              return (
                <button
                  key={entry.key}
                  type="button"
                  role="tab"
                  aria-selected={isSelectedTab}
                  className={`proxies-tab-btn ${isSelectedTab ? 'active' : ''}`}
                  onClick={() => setActiveTabKey(entry.key)}
                >
                  <Folder size={14} />
                  <span>{entry.label}</span>
                  <Badge tone={isSelectedTab ? 'accent' : 'neutral'}>{entry.members.length}</Badge>
                </button>
              );
            })}
            {visibleProviders.length > 0 && (
              <button
                type="button"
                role="tab"
                aria-selected={tabSelection.isProvidersTab}
                className={`proxies-tab-btn ${tabSelection.isProvidersTab ? 'active' : ''}`}
                onClick={() => setActiveTabKey(PROVIDERS_TAB_KEY)}
              >
                <Server size={14} />
                <span>{t('proxies.providers')}</span>
                <Badge tone={tabSelection.isProvidersTab ? 'accent' : 'neutral'}>
                  {visibleProviders.length}
                </Badge>
              </button>
            )}
          </div>

          {/* Drawer Member Subtabs when a [tag] Drawer Tab is active */}
          {tabSelection.activeDrawer && (
            <div className="proxies-subtab-strip" role="tablist">
              {tabSelection.activeDrawer.members.map((m) => {
                const selectedMember = tabSelection.activeGroupName === m.name;
                return (
                  <button
                    key={m.name}
                    type="button"
                    role="tab"
                    aria-selected={selectedMember}
                    className={`proxies-subtab-btn ${selectedMember ? 'active' : ''}`}
                    onClick={() =>
                      setDrawerGroupMap((prev) => ({
                        ...prev,
                        [tabSelection.activeDrawer!.key]: m.name,
                      }))
                    }
                  >
                    <BrandIcon name={m.name} size={13} />
                    <span>{m.label}</span>
                  </button>
                );
              })}
            </div>
          )}

          {/* Active Tab Body */}
          {tabSelection.isProvidersTab ? (
            renderProvidersSection(true)
          ) : (
            activeTabGroupData?.group && (
              <>
                <div className="proxies-group-banner">
                  <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                    <div className="m-card-icon">
                      <BrandIcon name={activeTabGroupData.groupName} size={18} />
                    </div>
                    <div style={{ minWidth: 0 }}>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                        <span style={{ fontWeight: 700, fontSize: 15 }}>
                          {activeTabGroupData.groupName}
                        </span>
                        {AUTO_BADGE_GROUP_TYPES.has(activeTabGroupData.group.type) && (
                          <Badge tone="neutral">{activeTabGroupData.group.type}</Badge>
                        )}
                        <Badge tone="neutral">
                          {t('proxies.nodesCount', undefined, {
                            count: activeTabGroupData.visibleNodes.length,
                          })}
                        </Badge>
                      </div>
                      {activeTabGroupData.group.now && (
                        <div
                          style={{
                            fontSize: 12,
                            color: 'var(--text-muted)',
                            marginTop: 2,
                            overflow: 'hidden',
                            textOverflow: 'ellipsis',
                            whiteSpace: 'nowrap',
                          }}
                        >
                          {activeTabGroupData.group.now}
                        </div>
                      )}
                    </div>
                  </div>
                  <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                    {activeTabGroupData.group.now &&
                      (() => {
                        const d = getNodeDelay(
                          proxies,
                          testedDelays,
                          activeTabGroupData.group.now
                        );
                        return d > 0 ? (
                          <Badge tone={d <= 150 ? 'success' : d <= 400 ? 'warning' : 'danger'}>
                            <span className="tabular">{d} ms</span>
                          </Badge>
                        ) : null;
                      })()}
                  </div>
                </div>

                <div className="proxies-nodes-grid-tab" style={{ gridTemplateColumns }}>
                  {activeTabGroupData.visibleNodes.map((nodeName) =>
                    renderNodeCard(
                      activeTabGroupData.groupName,
                      nodeName,
                      activeTabGroupData.variantMap.get(nodeName) ?? [],
                      activeTabGroupData.group?.now,
                      activeTabGroupData.selectable
                    )
                  )}
                </div>
              </>
            )
          )}
        </div>
      ) : (
        <>
          {/* Classic Accordion List Mode */}
          {visibleEntries.map((entry) => {
            if (entry.kind === 'group') {
              return renderGroupAccordion(entry.name, entry.label);
            }
            const drawerOpen = isExpanded(entry.key);
            return (
              <div key={entry.key} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                <div className="proxies-group-card">
                  <div
                    role="button"
                    tabIndex={0}
                    aria-expanded={drawerOpen}
                    className="proxies-group-header"
                    onClick={() => toggleExpanded(entry.key)}
                    onKeyDown={(ev) => {
                      if (ev.key === 'Enter' || ev.key === ' ') {
                        ev.preventDefault();
                        toggleExpanded(entry.key);
                      }
                    }}
                  >
                    <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                      <div className="m-card-icon">
                        <Folder size={18} />
                      </div>
                      <span style={{ fontWeight: 700, fontSize: 14 }}>{entry.label}</span>
                      <Badge tone="accent">
                        {t('proxies.groupsCount', undefined, { count: entry.members.length })}
                      </Badge>
                    </div>
                    {drawerOpen ? <ChevronDown size={18} /> : <ChevronRight size={18} />}
                  </div>
                </div>
                {drawerOpen &&
                  entry.members.map((m) => renderGroupAccordion(m.name, m.label, entry.key))}
              </div>
            );
          })}

          {renderProvidersSection(false)}
        </>
      )}

      {/* Floating Action Dock (FlClash Style) */}
      {coreStatus.state === 'running' && fabTarget && fabGroupState?.group && (
        <div className="proxies-fab-dock">
          {fabGroupState.targetBaseOrNode && (
            <button
              type="button"
              className="proxies-fab-mini"
              title={t('proxies.locate', 'Locate Active')}
              aria-label={t('proxies.locate', 'Locate Active')}
              onClick={() =>
                locateNode(
                  fabTarget.groupName,
                  fabGroupState.targetBaseOrNode,
                  fabTarget.drawerKey
                )
              }
            >
              <Crosshair size={18} />
            </button>
          )}
          <button
            type="button"
            className="proxies-fab-main"
            disabled={fabTesting}
            onClick={() => void testGroupDelay(fabTarget.groupName)}
          >
            <Zap size={16} />
            <span>
              {fabTesting ? t('proxies.testing', 'Testing...') : t('proxies.testGroup')}
            </span>
          </button>
        </div>
      )}

      {/* Relay Variant Popover */}
      {popover && (
        <div
          role="menu"
          tabIndex={-1}
          className="proxies-variant-popover"
          style={{ left: popover.x, top: popover.y }}
          onClick={(ev) => ev.stopPropagation()}
          onKeyDown={(ev) => {
            if (ev.key === 'Escape') setPopover(null);
          }}
        >
          <div
            style={{
              fontSize: 11,
              fontWeight: 700,
              color: 'var(--text-muted)',
              padding: '4px 8px',
            }}
          >
            {popover.baseName} · {t('proxies.variants')}
          </div>
          {settings.allowDirectLanding && Boolean(proxies[popover.baseName]) && (
            <button
              type="button"
              className={`proxies-node-card ${proxies[popover.groupName]?.now === popover.baseName ? 'selected' : ''}`}
              onClick={() => {
                selectNode(popover.groupName, popover.baseName);
                setPopover(null);
              }}
            >
              <span style={{ fontSize: 13, fontWeight: 600 }}>
                {popover.baseName} {t('proxies.directLanding', '(Direct)')}
              </span>
            </button>
          )}
          {popover.variants.map((variant) => {
            const tag = parseRelayName(variant)?.tag ?? variant;
            const selected = proxies[popover.groupName]?.now === variant;
            const delay = getNodeDelay(proxies, testedDelays, variant);
            return (
              <button
                key={variant}
                type="button"
                className={`proxies-node-card ${selected ? 'selected' : ''}`}
                onClick={() => {
                  selectNode(popover.groupName, variant);
                  setPopover(null);
                }}
              >
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                  <span style={{ fontSize: 13, fontWeight: 600 }}>{tag}</span>
                  <span
                    className="tabular"
                    style={{
                      fontSize: 11,
                      fontWeight: 600,
                      color: delay >= 0 ? delayColor(delay) : 'var(--text-muted)',
                    }}
                  >
                    {delay > 0 ? `${delay} ms` : delay === 0 ? t('proxies.timeout') : '—'}
                  </span>
                </div>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
