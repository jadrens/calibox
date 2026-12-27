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
  const { t } = useI18n();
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
              <Button kind="quiet" small icon={t('Test')} disabled={busy} onClick={() => void nodes.testGroup(name)}>
                {busy ? <Spinner /> : <Zap size={15} />}
              </Button>
            </span>
            {delay !== null && (
              <span className="num group-delay" style={{ color: delayColor(delay) }}>
                {formatDelayText(delay, t)}
              </span>
            )}
            <ChevronDown size={18} className="group-arrow" />
          </div>
          <div className="group-now">
            <i style={{ background: delay === null ? 'var(--outline)' : delayColor(delay) }} />
            <span className="clip" title={chain.join(' › ')}>
              {chain.join(' › ') || t('Automatic')}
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
}

export function NodesPage() {
  const { t } = useI18n();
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

  const title = t('Nodes');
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
          <Tag tone="accent">{t('{0} groups', names.length)}</Tag>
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
          <Button icon={t('Test all groups')} disabled={testing} onClick={() => void nodes.testAll(names)}>
            {testing ? <Spinner /> : <Zap size={17} />}
          </Button>
          <Button
            icon={anyOpen ? t('Collapse all') : t('Expand all')}
            disabled={Boolean(query)}
            onClick={() => setOpened(anyOpen ? [] : allKeys)}
          >
            {anyOpen ? <ChevronsDownUp size={17} /> : <ChevronsUpDown size={17} />}
          </Button>
          <Button icon={t('Display settings')} onClick={() => setDialog('display')}>
            <SlidersHorizontal size={17} />
          </Button>
        </>
      }
    >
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
