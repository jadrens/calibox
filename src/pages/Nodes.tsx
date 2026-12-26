import { useAtom, useAtomValue } from 'jotai';
import { PinOff, Zap } from 'lucide-react';
import { type MouseEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, CoreStopped, Empty, Menu, type MenuState, Modal, Page, SearchBox, Segmented, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { activeGroupAtom, apiConfigAtom, attempt } from '~/store/app';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { delayColor, formatDelayText, formatProxyType, latestDelay, orderProxyGroups, resolveDelay } from '~/utils/format';
import { type FoldedNodeGroup, foldRelayNodes, parseGroupName } from '~/utils/relayNames';

type Sort = 'default' | 'delay' | 'name';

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
        <select
          className="select"
          aria-label={tr('前置代理', 'Upstream')}
          value={info.selected}
          disabled={info.locked}
          onChange={(e) => void apply(() => caliboxApi.setDialer(api, info.name, e.target.value))}
        >
          {choices.map((c) => (
            <option key={c} value={c}>
              {c === info.default ? tr(`${c}（默认）`, `${c} (default)`) : c}
            </option>
          ))}
        </select>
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
      {editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={reload} />}
    </>
  );
}

export function NodesPage() {
  const { tr, isZh } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running, mode } = useCore();
  const [proxies, setProxies] = useState<Record<string, ProxyItem> | null>(null);
  const [dialers, setDialers] = useState<Record<string, DialerInfo>>({});
  const [view, setView] = useState<'nodes' | 'dialers'>('nodes');
  const [groupName, setGroupName] = useAtom(activeGroupAtom);
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<Sort>('default');
  const [hideFailed, setHideFailed] = useState(false);
  const [testing, setTesting] = useState<string[]>([]);
  const [menu, setMenu] = useState<MenuState | null>(null);
  const [editing, setEditing] = useState<DialerInfo | null>(null);

  const load = useCallback(async () => {
    if (!running) return;
    await attempt(async () => {
      const [p, d] = await Promise.all([caliboxApi.getProxies(api), caliboxApi.getDialers(api).catch(() => ({ dialers: {} }))]);
      setProxies(p.proxies ?? {});
      setDialers(d.dialers ?? {});
    });
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const groups = useMemo(() => orderProxyGroups(proxies ?? {}, mode), [proxies, mode]);
  const drawers = useMemo(() => {
    const map = new Map<string, ProxyItem[]>();
    for (const g of groups) {
      const key = parseGroupName(g.name).drawer ?? '';
      map.set(key, [...(map.get(key) ?? []), g]);
    }
    return [...map].sort(([a], [b]) => Number(a !== '') - Number(b !== ''));
  }, [groups]);
  const group = groups.find((g) => g.name === groupName) ?? drawers[0]?.[1][0];

  const nodes = useMemo(() => {
    if (!group || !proxies) return [];
    const q = search.trim().toLowerCase();
    const list = foldRelayNodes(
      (group.all ?? []).filter((n) => (!q || n.toLowerCase().includes(q)) && !(hideFailed && resolveDelay(proxies, n) === 0)),
    );
    if (sort === 'name') list.sort((a, b) => a.base.localeCompare(b.base));
    if (sort === 'delay') {
      const rank = (f: FoldedNodeGroup) => resolveDelay(proxies, f.primary) || Number.MAX_SAFE_INTEGER;
      list.sort((a, b) => rank(a) - rank(b));
    }
    return list;
  }, [group, proxies, search, sort, hideFailed]);

  const title = tr('节点', 'Nodes');
  if (!running) return <CoreStopped title={title} />;

  const test = async (key: string, action: () => Promise<unknown>) => {
    setTesting((prev) => [...prev, key]);
    await attempt(action);
    await load();
    setTesting((prev) => prev.filter((k) => k !== key));
  };
  const select = async (node: string) => {
    if (!group) return;
    await attempt(() => caliboxApi.selectProxy(api, group.name, node));
    await load();
    void tauriApi.syncTrayProxies().catch(() => {});
  };
  const pick = (e: MouseEvent, f: FoldedNodeGroup) => {
    if (f.variants.length === 1) return void select(f.primary);
    setMenu({
      x: e.clientX,
      y: e.clientY,
      items: f.variants.map((v) => {
        const delay = latestDelay(proxies?.[v.name]);
        return {
          label: v.tag ?? v.name,
          hint: <span style={{ color: delayColor(delay) }}>{formatDelayText(delay, isZh)}</span>,
          run: () => select(v.name),
        };
      }),
    });
  };

  const selectable = group && !['LoadBalance', 'Relay'].includes(group.type);
  return (
    <>
      <Page
        fill
        title={title}
        tools={
          <Segmented
            value={view}
            label={tr('显示内容', 'View')}
            onChange={setView}
            options={[
              { value: 'nodes', label: tr('选择节点', 'Pick nodes') },
              { value: 'dialers', label: tr('前置代理', 'Upstreams') },
            ]}
          />
        }
      >
        {view === 'dialers' && <DialerTable dialers={dialers} reload={load} />}
        {view === 'nodes' && proxies && !group && <Empty title={tr('这个配置没有策略组', 'This profile has no groups')} />}
      {view === 'nodes' && group && proxies && (
        <div className="nodes">
          <div className="nodes-groups">
            {drawers.map(([drawer, list]) => (
              <div key={drawer}>
                {drawer && <h3>{drawer}</h3>}
                {list.map((g) => (
                  <button
                    key={g.name}
                    type="button"
                    className={g.name === group.name ? 'active' : ''}
                    aria-current={g.name === group.name}
                    onClick={() => setGroupName(g.name)}
                  >
                    <b className="clip">{parseGroupName(g.name).displayName}</b>
                    <small className="clip">{g.now || formatProxyType(g.type, isZh)}</small>
                  </button>
                ))}
              </div>
            ))}
          </div>
          <div className="nodes-main">
            <div className="nodes-bar">
              <SearchBox value={search} placeholder={tr('搜索节点', 'Search nodes')} onChange={setSearch} />
              <select className="select" aria-label={tr('排序', 'Sort')} value={sort} onChange={(e) => setSort(e.target.value as Sort)}>
                <option value="default">{tr('默认顺序', 'Default order')}</option>
                <option value="delay">{tr('延迟最低', 'Lowest delay')}</option>
                <option value="name">{tr('按名称', 'By name')}</option>
              </select>
              <Button kind="quiet" aria-pressed={hideFailed} onClick={() => setHideFailed((v) => !v)}>
                {tr('隐藏超时', 'Hide failed')}
              </Button>
              <span className="grow" />
              {group.fixed && (
                <Button onClick={() => void test('unpin', () => caliboxApi.unpinGroup(api, group.name))}>
                  <PinOff size={14} />
                  {tr('恢复自动', 'Automatic')}
                </Button>
              )}
              <Button
                kind="primary"
                disabled={testing.includes(group.name)}
                onClick={() => void test(group.name, () => caliboxApi.testGroupDelay(api, group.name))}
              >
                <Zap size={14} />
                {testing.includes(group.name) ? tr('测速中…', 'Testing…') : tr('测速', 'Test')}
              </Button>
            </div>
            <div className="scroll">
              {nodes.length === 0 ? (
                <Empty title={tr('没有符合条件的节点', 'No matching node')} />
              ) : (
                <div className="nodes-grid">
                  {nodes.map((f) => {
                    const name = f.variants.find((v) => v.name === group.now)?.name ?? f.primary;
                    const chosen = f.variants.some((v) => v.name === group.now);
                    const item = proxies[name];
                    const delay = resolveDelay(proxies, name);
                    const dialer = dialers[name];
                    const variant = f.variants.length > 1 ? f.variants.find((v) => v.name === name)?.tag : null;
                    return (
                      <div key={f.key} className={`node ${chosen ? 'selected' : ''}`}>
                        <button type="button" className="node-pick" disabled={!selectable} aria-pressed={chosen} onClick={(e) => pick(e, f)}>
                          <b className="clip" title={f.base}>
                            {f.base}
                          </b>
                          <small className="clip">
                            {item?.now ?? formatProxyType(item?.type, isZh)}
                            {variant && ` · ${tr(`${variant}，共 ${f.variants.length} 条线路`, `${variant}, ${f.variants.length} routes`)}`}
                          </small>
                        </button>
                        {dialer && (
                          <button type="button" className="via muted" title={tr('更改前置代理', 'Change upstream')} onClick={() => setEditing(dialer)}>
                            <small className="clip" style={{ maxWidth: 70 }}>
                              ⇠ {dialer.now}
                            </small>
                          </button>
                        )}
                        <button
                          type="button"
                          className="delay"
                          title={tr('测试这个节点', 'Test this node')}
                          style={{ color: delayColor(delay) }}
                          onClick={() => void test(name, () => caliboxApi.testProxyDelay(api, name))}
                        >
                          {testing.includes(name) ? '…' : formatDelayText(delay, isZh)}
                        </button>
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          </div>
        </div>
      )}
      </Page>
      {menu && <Menu menu={menu} onClose={() => setMenu(null)} />}
      {editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={load} />}
    </>
  );
}
