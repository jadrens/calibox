import { useAtom, useAtomValue } from 'jotai';
import { ChevronDown, ChevronsDownUp, ChevronsUpDown, Crosshair, Folder, Link, PinOff, Plus, SlidersHorizontal, Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { memo, type ReactNode, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { SETTLE, useTiming } from '~/app/motion';
import { useCore } from '~/app/useCore';
import { type Nodes, useNodes } from '~/app/useNodes';
import { AddNodesDialog } from '~/components/AddNodes';
import { Delay } from '~/components/Delay';
import { DialerDialog, DialersDialog, isChained } from '~/components/Dialers';
import { NodeDisplay } from '~/components/NodeDisplay';
import { NodeGrid } from '~/components/NodeGrid';
import { NodeName } from '~/components/NodeName';
import { TypeLabel } from '~/components/TypeLabel';
import { Button, CoreStopped, Empty, Loading, LoadFailed, Modal, Page, SearchBox, Swap, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { foldRelayNodesAtom, profilesAtom } from '~/store/app';
import { hideFailedAtom, nodeSortAtom, openGroupsAtom } from '~/store/nodes';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { delayColor, resolveDelay } from '~/utils/format';
import { groupEntries, listNodes, nameMatches, type NodeFilter, nowChain } from '~/utils/nodeList';
import { foldedNodeGroupsEqual, isGroupGridEqual } from '~/utils/nodesState';
import { type FoldedNodeGroup, parseGroupName } from '~/utils/relayNames';

type Shown = { open: boolean; list: FoldedNodeGroup[] };
const CLOSED_SHOWN: Shown = { open: false, list: [] };
const drawerKey = (name: string) => `[${name}]`;
const flip = (list: string[], key: string) => (list.includes(key) ? list.filter((k) => k !== key) : [...list, key]);

function Reveal({ open, children }: { open: boolean; children: ReactNode }) {
  return (
    <AnimatePresence initial={false}>
      {open && (
        <motion.div
          className="reveal"
          initial={{ height: 0, opacity: 0 }}
          animate={{ height: 'auto', opacity: 1 }}
          exit={{ height: 0, opacity: 0 }}
          transition={useTiming(SETTLE)}
        >
          {children}
        </motion.div>
      )}
    </AnimatePresence>
  );
}

function SwitchBehavior({ value }: { value: string | undefined }) {
  const { t } = useI18n();
  const tips: Record<string, [tone: 'success' | 'accent' | 'warning', tip: string]> = {
    'trans-conn': ['success', t('On switch, TCP reconnects at once and UDP moves over smoothly')],
    'keep-conn': ['accent', t('Existing connections stay on the old node until they close')],
    'reset-conn': ['warning', t('Existing connections are closed on switch')],
  };
  const known = value ? tips[value] : undefined;
  if (!known) return null;
  return (
    <span className="switch-tag wide-only" title={known[1]}>
      <Tag tone={known[0]}>{value}</Tag>
    </span>
  );
}

type GroupCardProps = {
  name: string;
  group: ProxyItem;
  delay: number | null;
  chainText: string;
  busy: boolean;
  nodes: Nodes;
  shown: Shown;
  onToggle: (name: string) => void;
  onDialer: (info: DialerInfo) => void;
};

function areGroupCardsEqual(prev: GroupCardProps, next: GroupCardProps): boolean {
  if (
    prev.name !== next.name ||
    prev.group !== next.group ||
    prev.delay !== next.delay ||
    prev.chainText !== next.chainText ||
    prev.busy !== next.busy ||
    prev.shown !== next.shown ||
    prev.onToggle !== next.onToggle ||
    prev.onDialer !== next.onDialer ||
    prev.nodes.testGroup !== next.nodes.testGroup ||
    prev.nodes.unpin !== next.nodes.unpin ||
    prev.nodes.select !== next.nodes.select ||
    prev.nodes.testNode !== next.nodes.testNode
  ) {
    return false;
  }
  if (!next.shown.open) return true;
  if (prev.nodes === next.nodes) return true;
  return isGroupGridEqual(
    next.group,
    next.shown.list,
    prev.nodes.proxies ?? {},
    next.nodes.proxies ?? {},
    prev.nodes.dialers,
    next.nodes.dialers,
    prev.nodes.testing,
    next.nodes.testing,
  );
}

const GroupCard = memo(function GroupCard({
  name,
  group,
  delay,
  chainText,
  busy,
  nodes,
  shown,
  onToggle,
  onDialer,
}: GroupCardProps) {
  const { t } = useI18n();
  const card = useRef<HTMLElement>(null);
  const { open, list } = shown;
  const label = parseGroupName(name).displayName;

  const toggle = () => {
    onToggle(name);
    const scroller = card.current?.closest('.page-body');
    if (open && card.current && scroller && card.current.getBoundingClientRect().top < scroller.getBoundingClientRect().top) {
      card.current.scrollIntoView({ block: 'start' });
    }
  };
  const locate = () => {
    if (!open) onToggle(name);
    setTimeout(() => card.current?.querySelector('.node.on')?.scrollIntoView({ block: 'center', behavior: 'smooth' }), open ? 0 : 340);
  };

  return (
    <article ref={card} className={`group ${open ? 'open' : ''}`}>
      <div
        className="group-head"
        onContextMenu={(e) => {
          e.preventDefault();
          if (!busy) void nodes.testGroup(name);
        }}
      >
        <div className="group-bar">
          <button type="button" className="card-hit" aria-expanded={open} aria-label={label} onClick={toggle} />
          <div className="row">
            <b className="clip">
              <NodeName name={label} group size={16} />
            </b>
            <span className="tag type">
              <TypeLabel type={group.type} />
            </span>
            <SwitchBehavior value={group['switch-behavior']} />
            {group.fixed && (
              <button
                type="button"
                className="tag warning pinned"
                title={t('Pinned by hand. Click to return to automatic')}
                onClick={() => void nodes.unpin(name)}
              >
                <PinOff size={12} />
                {t('Pinned')}
              </button>
            )}
            <span className="grow" />
            <span className={`group-tools ${busy ? 'busy' : ''}`}>
              {group.now && (
                <Button kind="quiet" small icon={t('Go to the current node')} onClick={locate}>
                  <Crosshair size={15} />
                </Button>
              )}
              <Button kind="quiet" small icon={t('Test')} busy={busy} onClick={() => void nodes.testGroup(name)}>
                <Zap size={15} />
              </Button>
            </span>
            {delay !== null && (
              <span className="num group-delay" style={{ color: delayColor(delay) }}>
                <Delay busy={false} waiting={busy} delay={delay} />
              </span>
            )}
            <ChevronDown size={18} className="group-arrow" />
          </div>
          <div className="group-now">
            <i style={{ background: delay === null ? 'var(--outline)' : delayColor(delay) }} />
            <span className="grow" title={chainText}>
              <Swap id={chainText}>{chainText || t('Automatic')}</Swap>
            </span>
          </div>
        </div>
      </div>
      <Reveal open={open}>
        <div className="group-body">
          {list.length === 0 ? (
            <p className="muted">{t('No node to show.')}</p>
          ) : (
            <NodeGrid group={group} list={list} nodes={nodes} onDialer={onDialer} />
          )}
        </div>
      </Reveal>
    </article>
  );
}, areGroupCardsEqual);

export function NodesPage() {
  const { t } = useI18n();
  const { running } = useCore();
  const nodes = useNodes();
  const { proxies, dialers, groups } = nodes;
  const fold = useAtomValue(foldRelayNodesAtom);
  const sort = useAtomValue(nodeSortAtom);
  const hideFailed = useAtomValue(hideFailedAtom);
  const [opened, setOpened] = useAtom(openGroupsAtom);
  const [flipped, setFlipped] = useState<string[]>([]);
  const [search, setSearch] = useState('');
  const [dialog, setDialog] = useState<'hops' | 'display' | 'add' | null>(null);
  const [editing, setEditing] = useState<DialerInfo | null>(null);
  const profile = useAtomValue(profilesAtom)?.find((p) => p.active);
  const query = search.trim();
  const queryRef = useRef(query);
  queryRef.current = query;
  const top = useRef<HTMLDivElement>(null);
  const prevShownRef = useRef<Map<string, Shown>>(new Map());
  useEffect(() => {
    setFlipped((prev) => (prev.length === 0 ? prev : []));
    top.current?.closest('.page-body')?.scrollTo({ top: 0 });
  }, [query]);

  const openedSet = useMemo(() => new Set(opened), [opened]);
  const flippedSet = useMemo(() => new Set(flipped), [flipped]);
  const names = useMemo(() => groups.map((g) => g.name), [groups]);
  const shown = useMemo(() => {
    const prevMap = prevShownRef.current;
    const map = new Map<string, Shown>();
    const filter: NodeFilter = { query: '', sort, hideFailed, fold };
    for (const g of groups) {
      const matched = !query || nameMatches(g.name, query);
      const open = query ? matched === flippedSet.has(g.name) : openedSet.has(g.name);
      const list = open || !matched ? listNodes(g.all ?? [], proxies ?? {}, { ...filter, query: matched ? '' : query }) : [];
      if (matched || list.length > 0) {
        if (!open && list.length === 0) {
          map.set(g.name, CLOSED_SHOWN);
        } else {
          const prevEntry = prevMap.get(g.name);
          if (prevEntry && prevEntry.open === open && foldedNodeGroupsEqual(prevEntry.list, list)) {
            map.set(g.name, prevEntry);
          } else {
            map.set(g.name, { open, list });
          }
        }
      }
    }
    prevShownRef.current = map;
    return map;
  }, [groups, proxies, openedSet, flippedSet, query, sort, hideFailed, fold]);
  const entries = useMemo(() => groupEntries(names.filter((n) => shown.has(n))), [names, shown]);
  const allKeys = useMemo(
    () => groupEntries(names).flatMap((e) => (e.kind === 'drawer' ? [drawerKey(e.name), ...e.members] : [e.name])),
    [names],
  );
  const toggle = useCallback(
    (key: string) => {
      if (queryRef.current) setFlipped((prev) => flip(prev, key));
      else setOpened((prev) => flip(prev, key));
    },
    [setOpened],
  );

  const title = t('Nodes');
  if (!running) return <CoreStopped title={title} />;

  const drawerOpen = (name: string) => (query ? !flippedSet.has(drawerKey(name)) : openedSet.has(drawerKey(name)));
  const anyOpen = allKeys.some((key) => openedSet.has(key));
  const hops = Object.values(dialers);
  const hopCount = hops.filter(isChained).length;
  const testing = names.some((n) => nodes.testing.has(n));
  const proxyMap = proxies ?? {};

  const card = (name: string) => {
    const group = proxyMap[name];
    if (!group) return null;
    const chainText = nowChain(proxyMap, name)
      .map((n) => parseGroupName(n).displayName)
      .join(' › ');
    return (
      <GroupCard
        key={name}
        name={name}
        group={group}
        delay={resolveDelay(proxyMap, name)}
        chainText={chainText}
        busy={nodes.testing.has(name)}
        nodes={nodes}
        shown={shown.get(name) ?? CLOSED_SHOWN}
        onToggle={toggle}
        onDialer={setEditing}
      />
    );
  };

  return (
    <Page
      title={
        <>
          <h1>{title}</h1>
          {proxies && <Tag tone="accent">{t('{0} groups', names.length)}</Tag>}
        </>
      }
      tools={
        <>
          <SearchBox value={search} placeholder={t('Search groups or nodes')} onChange={setSearch} />
          {hops.length > 0 && (
            <Button title={t('Front hops')} onClick={() => setDialog('hops')}>
              <Link size={15} />
              <span className="wide-only">{t('Front hops')}</span>
              {hopCount > 0 && <span className="num">{hopCount}</span>}
            </Button>
          )}
          {profile && (
            <Button icon={t('Add nodes from links')} onClick={() => setDialog('add')}>
              <Plus size={17} />
            </Button>
          )}
          {nodes.progress && (
            <span className="muted num" role="status">
              {t('Tested {0} of {1}', nodes.progress.done, nodes.progress.total)}
            </span>
          )}
          <Button icon={t('Test all groups')} busy={testing} disabled={names.length === 0} onClick={() => void nodes.testAll(names)}>
            <Zap size={17} />
          </Button>
          <Button
            icon={anyOpen ? t('Collapse all') : t('Expand all')}
            disabled={Boolean(query) || names.length === 0}
            onClick={() =>
              setOpened((prev) => {
                const next = anyOpen ? [] : allKeys;
                return prev.length === next.length && prev.every((k, i) => k === next[i]) ? prev : next;
              })
            }
          >
            {anyOpen ? <ChevronsDownUp size={17} /> : <ChevronsUpDown size={17} />}
          </Button>
          <Button icon={t('Display settings')} onClick={() => setDialog('display')}>
            <SlidersHorizontal size={17} />
          </Button>
        </>
      }
    >
      {nodes.progress && (
        <div className="test-progress" aria-hidden="true">
          <i style={{ transform: `scaleX(${nodes.progress.done / Math.max(1, nodes.progress.total)})` }} />
        </div>
      )}
      {!proxies && (nodes.error ? <LoadFailed error={nodes.error} onRetry={nodes.load} /> : <Loading rows={6} tall />)}
      {proxies && entries.length === 0 && (
        <Empty title={query ? t('No matching group or node') : t('This profile has no groups')} />
      )}
      <div ref={top} className="columns-box">
        <div className="columns">
          {[0, 1].map((side) => (
            <div key={side} className="column stagger">
              {entries.map((entry, i) =>
                i % 2 !== side ? null : (
                  <div key={`${entry.kind}:${entry.name}`} style={{ order: i }}>
                    {entry.kind === 'group' ? (
                      card(entry.name)
                    ) : (
                      <article className={`drawer ${drawerOpen(entry.name) ? 'open' : ''}`}>
                        <div className="group-bar">
                          <button
                            type="button"
                            className="card-hit"
                            aria-expanded={drawerOpen(entry.name)}
                            aria-label={entry.name}
                            onClick={() => toggle(drawerKey(entry.name))}
                          />
                          <div className="row">
                            <b className="clip">
                              <span className="name-icon">
                                <Folder size={16} />
                              </span>
                              {entry.name}
                            </b>
                            <Tag>{t('{0} groups', entry.members.length)}</Tag>
                            <span className="grow" />
                            <ChevronDown size={18} className="group-arrow" />
                          </div>
                          <div className="group-now">
                            <span className="clip">{entry.members.map((m) => parseGroupName(m).displayName).join(' · ')}</span>
                          </div>
                        </div>
                        <Reveal open={drawerOpen(entry.name)}>
                          <div className="drawer-body">{entry.members.map(card)}</div>
                        </Reveal>
                      </article>
                    )}
                  </div>
                ),
              )}
            </div>
          ))}
        </div>
      </div>
      <AnimatePresence>
        {dialog === 'hops' && <DialersDialog dialers={dialers} onClose={() => setDialog(null)} onEdit={setEditing} />}
        {dialog === 'add' && profile && <AddNodesDialog profile={profile} onClose={() => setDialog(null)} />}
        {dialog === 'display' && (
          <Modal title={t('Display settings')} onClose={() => setDialog(null)}>
            <NodeDisplay />
          </Modal>
        )}
      </AnimatePresence>
      <AnimatePresence>{editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={nodes.load} />}</AnimatePresence>
    </Page>
  );
}
