import { useAtom, useAtomValue } from 'jotai';
import { ChevronDown, ChevronsDownUp, ChevronsUpDown, Crosshair, Folder, Link, PinOff, SlidersHorizontal, Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { type ReactNode, useEffect, useMemo, useRef, useState } from 'react';
import { useCore } from '~/app/useCore';
import { type Nodes, useNodes } from '~/app/useNodes';
import { DialerDialog, DialersDialog, isChained } from '~/components/Dialers';
import { NodeDisplay } from '~/components/NodeDisplay';
import { NodeGrid } from '~/components/NodeGrid';
import { NodeName } from '~/components/NodeName';
import { TypeLabel } from '~/components/TypeLabel';
import { Button, CoreStopped, Empty, Modal, Page, SearchBox, Spinner, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { appSettingsAtom } from '~/store/app';
import { hideFailedAtom, nodeSortAtom, openGroupsAtom } from '~/store/nodes';
import type { DialerInfo } from '~/types/calibox';
import { delayColor, formatDelayText, resolveDelay } from '~/utils/format';
import { groupEntries, listNodes, nameMatches, type NodeFilter, nowChain } from '~/utils/nodeList';
import { type FoldedNodeGroup, parseGroupName } from '~/utils/relayNames';

type Shown = { open: boolean; list: FoldedNodeGroup[] };

function Reveal({ open, children }: { open: boolean; children: ReactNode }) {
  return (
    <AnimatePresence initial={false}>
      {open && (
        <motion.div
          className="reveal"
          initial={{ height: 0, opacity: 0 }}
          animate={{ height: 'auto', opacity: 1 }}
          exit={{ height: 0, opacity: 0 }}
          transition={{ type: 'spring', bounce: 0, visualDuration: 0.28 }}
        >
          {children}
        </motion.div>
      )}
    </AnimatePresence>
  );
}

function SwitchBehavior({ value }: { value: string | undefined }) {
  const { tr } = useI18n();
  const tips: Record<string, [tone: 'success' | 'accent' | 'warning', tip: string]> = {
    'trans-conn': ['success', tr('切换时 TCP 立即重连，UDP 平滑迁移', 'On switch, TCP reconnects at once and UDP moves over smoothly')],
    'keep-conn': ['accent', tr('旧连接留在原节点直到结束，新连接走新节点', 'Existing connections stay on the old node until they close')],
    'reset-conn': ['warning', tr('切换时断开旧连接', 'Existing connections are closed on switch')],
  };
  const known = value ? tips[value] : undefined;
  if (!known) return null;
  return (
    <span className="switch-tag wide-only" title={known[1]}>
      <Tag tone={known[0]}>{value}</Tag>
    </span>
  );
}

function GroupCard({
  name,
  nodes,
  shown,
  onToggle,
  onDialer,
}: {
  name: string;
  nodes: Nodes;
  shown: Shown;
  onToggle: () => void;
  onDialer: (info: DialerInfo) => void;
}) {
  const { tr, isZh } = useI18n();
  const card = useRef<HTMLElement>(null);
  const proxies = nodes.proxies ?? {};
  const group = proxies[name];
  const delay = resolveDelay(proxies, name);
  const busy = nodes.testing.includes(name);
  const { open, list } = shown;
  const label = parseGroupName(name).displayName;
  const chain = nowChain(proxies, name).map((n) => parseGroupName(n).displayName);

  const toggle = () => {
    onToggle();
    const scroller = card.current?.closest('.page-body');
    if (open && card.current && scroller && card.current.getBoundingClientRect().top < scroller.getBoundingClientRect().top) {
      card.current.scrollIntoView({ block: 'start' });
    }
  };
  const locate = () => {
    if (!open) onToggle();
    setTimeout(() => card.current?.querySelector('.node.on')?.scrollIntoView({ block: 'center', behavior: 'smooth' }), open ? 0 : 340);
  };

  return (
    <article ref={card} className={`group ${open ? 'open' : ''}`}>
      <div className="group-head">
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
                title={tr('已手动固定，点击恢复自动', 'Pinned by hand. Click to return to automatic')}
                onClick={() => void nodes.unpin(name)}
              >
                <PinOff size={12} />
                {tr('已固定', 'Pinned')}
              </button>
            )}
            <span className="grow" />
            <span className={`group-tools ${busy ? 'busy' : ''}`}>
              {group.now && (
                <Button kind="quiet" small icon={tr('定位当前节点', 'Go to the current node')} onClick={locate}>
                  <Crosshair size={15} />
                </Button>
              )}
              <Button kind="quiet" small icon={tr('测速', 'Test')} disabled={busy} onClick={() => void nodes.testGroup(name)}>
                {busy ? <Spinner /> : <Zap size={15} />}
              </Button>
            </span>
            {delay !== null && (
              <span className="num group-delay" style={{ color: delayColor(delay) }}>
                {formatDelayText(delay, isZh)}
              </span>
            )}
            <ChevronDown size={18} className="group-arrow" />
          </div>
          <div className="group-now">
            <i style={{ background: delay === null ? 'var(--outline)' : delayColor(delay) }} />
            <span className="clip" title={chain.join(' › ')}>
              {chain.join(' › ') || tr('自动分配', 'Automatic')}
            </span>
          </div>
        </div>
      </div>
      <Reveal open={open}>
        <div className="group-body">
          {list.length === 0 ? (
            <p className="muted">{tr('没有可显示的节点。', 'No node to show.')}</p>
          ) : (
            <NodeGrid group={group} list={list} nodes={nodes} onDialer={onDialer} />
          )}
        </div>
      </Reveal>
    </article>
  );
}

export function NodesPage() {
  const { tr } = useI18n();
  const { running } = useCore();
  const nodes = useNodes();
  const { proxies, dialers, groups } = nodes;
  const { foldRelayNodes: fold } = useAtomValue(appSettingsAtom);
  const sort = useAtomValue(nodeSortAtom);
  const hideFailed = useAtomValue(hideFailedAtom);
  const [opened, setOpened] = useAtom(openGroupsAtom);
  const [flipped, setFlipped] = useState<string[]>([]);
  const [search, setSearch] = useState('');
  const [dialog, setDialog] = useState<'hops' | 'display' | null>(null);
  const [editing, setEditing] = useState<DialerInfo | null>(null);
  const query = search.trim();
  const top = useRef<HTMLDivElement>(null);
  useEffect(() => {
    setFlipped([]);
    top.current?.closest('.page-body')?.scrollTo({ top: 0 });
  }, [query]);

  const names = useMemo(() => groups.map((g) => g.name), [groups]);
  const shown = useMemo(() => {
    const map = new Map<string, Shown>();
    const filter: NodeFilter = { query: '', sort, hideFailed, fold };
    for (const g of groups) {
      const matched = !query || nameMatches(g.name, query);
      const open = query ? matched === flipped.includes(g.name) : opened.includes(g.name);
      const list = open || !matched ? listNodes(g.all ?? [], proxies ?? {}, { ...filter, query: matched ? '' : query }) : [];
      if (matched || list.length > 0) map.set(g.name, { open, list });
    }
    return map;
  }, [groups, proxies, opened, flipped, query, sort, hideFailed, fold]);
  const entries = useMemo(() => groupEntries(names.filter((n) => shown.has(n))), [names, shown]);

  const title = tr('节点', 'Nodes');
  if (!running) return <CoreStopped title={title} />;

  const drawerKey = (name: string) => `[${name}]`;
  const flip = (list: string[], key: string) => (list.includes(key) ? list.filter((k) => k !== key) : [...list, key]);
  const toggle = (key: string) => (query ? setFlipped((prev) => flip(prev, key)) : setOpened((prev) => flip(prev, key)));
  const drawerOpen = (name: string) => (query ? !flipped.includes(drawerKey(name)) : opened.includes(drawerKey(name)));
  const allKeys = groupEntries(names).flatMap((e) => (e.kind === 'drawer' ? [drawerKey(e.name), ...e.members] : [e.name]));
  const anyOpen = allKeys.some((key) => opened.includes(key));
  const hops = Object.values(dialers);
  const hopCount = hops.filter(isChained).length;
  const testing = names.some((n) => nodes.testing.includes(n));

  const card = (name: string) => (
    <GroupCard
      key={name}
      name={name}
      nodes={nodes}
      shown={shown.get(name) ?? { open: false, list: [] }}
      onToggle={() => toggle(name)}
      onDialer={setEditing}
    />
  );

  return (
    <Page
      title={
        <>
          <h1>{title}</h1>
          <Tag tone="accent">{tr(`${names.length} 个组`, `${names.length} groups`)}</Tag>
        </>
      }
      tools={
        <>
          <SearchBox value={search} placeholder={tr('搜索组或节点', 'Search groups or nodes')} onChange={setSearch} />
          {hops.length > 0 && (
            <Button title={tr('前置代理', 'Front hops')} onClick={() => setDialog('hops')}>
              <Link size={15} />
              <span className="wide-only">{tr('前置代理', 'Front hops')}</span>
              {hopCount > 0 && <span className="num">{hopCount}</span>}
            </Button>
          )}
          <Button icon={tr('全部测速', 'Test all groups')} disabled={testing} onClick={() => void nodes.testAll(names)}>
            {testing ? <Spinner /> : <Zap size={17} />}
          </Button>
          <Button
            icon={anyOpen ? tr('全部收起', 'Collapse all') : tr('全部展开', 'Expand all')}
            disabled={Boolean(query)}
            onClick={() => setOpened(anyOpen ? [] : allKeys)}
          >
            {anyOpen ? <ChevronsDownUp size={17} /> : <ChevronsUpDown size={17} />}
          </Button>
          <Button icon={tr('显示设置', 'Display settings')} onClick={() => setDialog('display')}>
            <SlidersHorizontal size={17} />
          </Button>
        </>
      }
    >
      {proxies && entries.length === 0 && (
        <Empty title={query ? tr('没有符合条件的组或节点', 'No matching group or node') : tr('这个配置没有策略组', 'This profile has no groups')} />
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
                            <Tag>{tr(`${entry.members.length} 个组`, `${entry.members.length} groups`)}</Tag>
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
        {dialog === 'display' && (
          <Modal title={tr('显示设置', 'Display settings')} onClose={() => setDialog(null)}>
            <NodeDisplay />
          </Modal>
        )}
      </AnimatePresence>
      <AnimatePresence>{editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={nodes.load} />}</AnimatePresence>
    </Page>
  );
}
