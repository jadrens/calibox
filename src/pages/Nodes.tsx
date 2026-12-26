import { useAtomValue } from 'jotai';
import { Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore } from '~/app/useCore';
import { type Nodes, useNodes } from '~/app/useNodes';
import { NodeSheet } from '~/components/NodeSheet';
import { Button, CoreStopped, Empty, Modal, Page, SearchBox, Segmented, Select, Spinner, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, attempt } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { delayColor, formatDelayText, formatProxyType, resolveDelay } from '~/utils/format';
import { parseGroupName } from '~/utils/relayNames';

function DialerDialog({ info, onClose, onChange }: { info: DialerInfo; onClose: () => void; onChange: () => Promise<void> }) {
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const apply = async (action: () => Promise<unknown>) => {
    await attempt(action);
    await onChange();
    onClose();
  };
  const choices = [...new Set([info.default, ...info.groups.flatMap((g) => [g.name, ...g.all]), ...(info.candidates ?? [])])].filter(Boolean);
  return (
    <Modal
      title={tr(`${info.name} 的前置代理`, `Upstream for ${info.name}`)}
      onClose={onClose}
      footer={
        info.override && (
          <Button onClick={() => void apply(() => caliboxApi.resetDialer(api, info.name))}>{tr('恢复默认', 'Use default')}</Button>
        )
      }
    >
      <div className="stack">
        <p className="muted">
          {tr('先连到前置代理，再由它连这个节点。', 'Traffic goes through the upstream first, then to this node.')}
          <br />
          {tr(`实际使用：${info.now}`, `In use: ${info.now}`)}
        </p>
        <Select
          className="wide"
          label={tr('前置代理', 'Upstream')}
          value={info.selected}
          disabled={info.locked}
          onChange={(next) => void apply(() => caliboxApi.setDialer(api, info.name, next))}
          options={choices.map((c) => ({ value: c, label: c === info.default ? tr(`${c}（默认）`, `${c} (default)`) : c }))}
        />
      </div>
    </Modal>
  );
}

function DialerTable({ dialers, reload }: { dialers: Record<string, DialerInfo>; reload: () => Promise<void> }) {
  const { tr } = useI18n();
  const [search, setSearch] = useState('');
  const [editing, setEditing] = useState<DialerInfo | null>(null);
  const q = search.trim().toLowerCase();
  const list = Object.values(dialers)
    .filter((d) => !q || `${d.name}\n${d.now}\n${d.default}`.toLowerCase().includes(q))
    .sort((a, b) => a.name.localeCompare(b.name));
  return (
    <>
      <div style={{ padding: '0 0 10px' }}>
        <SearchBox value={search} placeholder={tr('搜索节点', 'Search nodes')} onChange={setSearch} />
      </div>
      {list.length === 0 ? (
        <Empty
          title={tr('没有可设置前置代理的节点', 'No node supports an upstream')}
          hint={tr('配置里写了 dialer 的节点会出现在这里。', 'Nodes with a dialer in the profile appear here.')}
        />
      ) : (
        <div className="scroll">
          <table className="table">
            <thead>
              <tr>
                <th>{tr('节点', 'Node')}</th>
                <th>{tr('默认前置', 'Default upstream')}</th>
                <th>{tr('正在使用', 'In use')}</th>
                <th style={{ width: 90 }} />
              </tr>
            </thead>
            <tbody>
              {list.map((d) => (
                <tr key={d.name}>
                  <td title={d.name}>{d.name}</td>
                  <td className="muted">{d.default}</td>
                  <td>
                    {d.now} {d.override && <Tag tone="accent">{tr('已改', 'Changed')}</Tag>}
                  </td>
                  <td className="right">
                    <Button small disabled={d.locked} onClick={() => setEditing(d)}>
                      {tr('更改', 'Change')}
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <AnimatePresence>{editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={reload} />}</AnimatePresence>
    </>
  );
}

function Health({ group, proxies }: { group: ProxyItem; proxies: Record<string, ProxyItem> }) {
  const counts = { good: 0, slow: 0, bad: 0, none: 0 };
  for (const n of group.all ?? []) {
    const delay = resolveDelay(proxies, n);
    counts[delay === null ? 'none' : delay <= 0 ? 'bad' : delay <= 200 ? 'good' : 'slow']++;
  }
  return (
    <div className="health" aria-hidden="true">
      {Object.entries(counts).map(([key, n]) => n > 0 && <motion.i key={key} layout className={key} style={{ flexGrow: n }} />)}
    </div>
  );
}

function GroupCard({ group, nodes, onOpen }: { group: ProxyItem; nodes: Nodes; onOpen: () => void }) {
  const { tr, isZh } = useI18n();
  const proxies = nodes.proxies ?? {};
  const delay = resolveDelay(proxies, group.name);
  const busy = nodes.testing.includes(group.name);
  const name = parseGroupName(group.name).displayName;
  return (
    <article className="card group">
      <button type="button" className="card-hit" aria-label={tr(`${name}，选择节点`, `${name}, pick a node`)} onClick={onOpen} />
      <div className="row">
        <span className="grow">
          <b className="clip">{name}</b>
          <small className="clip">
            {formatProxyType(group.type, isZh)} · {tr(`${group.all?.length ?? 0} 个节点`, `${group.all?.length ?? 0} nodes`)}
          </small>
        </span>
        <Button kind="quiet" icon={tr('测速', 'Test')} disabled={busy} onClick={() => void nodes.testGroup(group.name)}>
          {busy ? <Spinner /> : <Zap size={18} />}
        </Button>
      </div>
      <div className="group-now">
        <AnimatePresence mode="wait" initial={false}>
          <motion.span
            key={group.now}
            className="clip grow"
            initial={{ opacity: 0, y: 8 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -8 }}
            transition={{ duration: 0.13 }}
          >
            {group.now ? parseGroupName(group.now).displayName : tr('自动分配', 'Automatic')}
          </motion.span>
        </AnimatePresence>
        <span className="num" style={{ color: delayColor(delay) }}>
          {formatDelayText(delay, isZh)}
        </span>
      </div>
      <Health group={group} proxies={proxies} />
    </article>
  );
}

export function NodesPage() {
  const { tr } = useI18n();
  const { running } = useCore();
  const nodes = useNodes();
  const { proxies, dialers, groups, load } = nodes;
  const [view, setView] = useState<'nodes' | 'dialers'>('nodes');
  const [open, setOpen] = useState<string | null>(null);
  const [editing, setEditing] = useState<DialerInfo | null>(null);

  const drawers = useMemo(() => {
    const map = new Map<string, ProxyItem[]>();
    for (const g of groups) {
      const key = parseGroupName(g.name).drawer ?? '';
      map.set(key, [...(map.get(key) ?? []), g]);
    }
    return [...map].sort(([a], [b]) => Number(a !== '') - Number(b !== ''));
  }, [groups]);

  const title = tr('节点', 'Nodes');
  if (!running) return <CoreStopped title={title} />;
  return (
    <Page
      fill={view === 'dialers'}
      title={title}
      tools={
        <Segmented
          value={view}
          label={tr('显示内容', 'View')}
          onChange={setView}
          options={[
            { value: 'nodes', label: tr('策略组', 'Groups') },
            { value: 'dialers', label: tr('前置代理', 'Upstreams') },
          ]}
        />
      }
    >
      {view === 'dialers' && <DialerTable dialers={dialers} reload={load} />}
      {view === 'nodes' && proxies && groups.length === 0 && <Empty title={tr('这个配置没有策略组', 'This profile has no groups')} />}
      {view === 'nodes' &&
        drawers.map(([drawer, list]) => (
          <section key={drawer}>
            {drawer && <div className="subhead">{drawer}</div>}
            <div className="groups stagger">
              {list.map((g) => (
                <GroupCard key={g.name} group={g} nodes={nodes} onOpen={() => setOpen(g.name)} />
              ))}
            </div>
          </section>
        ))}
      <AnimatePresence>{open && <NodeSheet key={open} name={open} nodes={nodes} onClose={() => setOpen(null)} onDialer={setEditing} />}</AnimatePresence>
      <AnimatePresence>{editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={load} />}</AnimatePresence>
    </Page>
  );
}
