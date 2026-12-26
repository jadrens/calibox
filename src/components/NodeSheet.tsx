import { Check, PinOff, SlidersHorizontal, X, Zap } from 'lucide-react';
import { motion } from 'motion/react';
import { useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import type { DialerInfo } from '~/types/calibox';
import { delayColor, formatDelayText, formatProxyType, resolveDelay } from '~/utils/format';
import { REGIONS, regionOf } from '~/utils/regions';
import { type FoldedNodeGroup, foldRelayNodes, parseGroupName } from '~/utils/relayNames';
import { Button, Chip, Empty, SearchBox, Select, Spinner, useLayer } from './ui';

type Sort = 'default' | 'delay' | 'name';

export const isSelectable = (type: string) => !['LoadBalance', 'Relay'].includes(type);

export function NodeSheet({
  name,
  nodes,
  onClose,
  onDialer,
}: {
  name: string;
  nodes: Nodes;
  onClose: () => void;
  onDialer?: (info: DialerInfo) => void;
}) {
  const { tr, isZh } = useI18n();
  const { proxies, dialers, testing } = nodes;
  const [search, setSearch] = useState('');
  const [region, setRegion] = useState('');
  const [sort, setSort] = useState<Sort>('default');
  const [hideFailed, setHideFailed] = useState(false);
  useLayer(onClose);

  const group = proxies?.[name];
  const regions = useMemo(() => {
    const found = new Set((group?.all ?? []).map(regionOf));
    return REGIONS.filter((r) => found.has(r.id));
  }, [group?.all]);
  const list = useMemo(() => {
    if (!group || !proxies) return [];
    const q = search.trim().toLowerCase();
    const folded = foldRelayNodes(
      (group.all ?? []).filter(
        (n) =>
          (!q || n.toLowerCase().includes(q)) &&
          (!region || regionOf(n) === region) &&
          !(hideFailed && resolveDelay(proxies, n) === 0),
      ),
    );
    if (sort === 'name') folded.sort((a, b) => a.base.localeCompare(b.base));
    if (sort === 'delay') {
      const rank = (f: FoldedNodeGroup) => resolveDelay(proxies, f.primary) || Number.MAX_SAFE_INTEGER;
      folded.sort((a, b) => rank(a) - rank(b));
    }
    return folded;
  }, [group, proxies, search, region, sort, hideFailed]);

  if (!group || !proxies) return null;
  const selectable = isSelectable(group.type);
  const busy = testing.includes(name);
  const order = list.length <= 60 ? list.map((f) => f.key).join('\n') : null;

  return createPortal(
    <motion.div
      className="backdrop side-sheet"
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0, pointerEvents: 'none', transition: { duration: 0.2 } }}
      transition={{ duration: 0.2 }}
      onClick={(e) => e.target === e.currentTarget && onClose()}
    >
      <motion.section
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-label={name}
        initial={{ x: 480 }}
        animate={{ x: 0 }}
        exit={{ x: 480, transition: { duration: 0.2, ease: [0.3, 0, 0.8, 0.15] } }}
        transition={{ type: 'spring', bounce: 0, visualDuration: 0.36 }}
      >
        <header>
          <div className="grow">
            <h2 className="clip">{parseGroupName(name).displayName}</h2>
            <small className="muted clip">
              {formatProxyType(group.type, isZh)} · {tr(`${group.all?.length ?? 0} 个节点`, `${group.all?.length ?? 0} nodes`)}
            </small>
          </div>
          {group.fixed && (
            <Button kind="quiet" onClick={() => void nodes.unpin(name)}>
              <PinOff size={16} />
              {tr('恢复自动', 'Automatic')}
            </Button>
          )}
          <Button kind="primary" disabled={busy} onClick={() => void nodes.testGroup(name)}>
            {busy ? <Spinner /> : <Zap size={16} />}
            {tr('测速', 'Test')}
          </Button>
          <Button kind="quiet" icon={tr('关闭', 'Close')} onClick={onClose}>
            <X size={20} />
          </Button>
        </header>
        <div className="sheet-tools">
          <SearchBox value={search} placeholder={tr('搜索节点', 'Search nodes')} onChange={setSearch} />
          <Select
            value={sort}
            label={tr('排序', 'Sort')}
            onChange={setSort}
            options={[
              { value: 'default', label: tr('默认顺序', 'Default order') },
              { value: 'delay', label: tr('延迟最低', 'Lowest delay') },
              { value: 'name', label: tr('按名称', 'By name') },
            ]}
          />
        </div>
        <div className="chips">
          {regions.length > 1 && regions.map((r) => (
            <Chip key={r.id} on={region === r.id} onClick={() => setRegion(region === r.id ? '' : r.id)}>
              {tr(r.zh, r.en)}
            </Chip>
          ))}
          <Chip on={hideFailed} onClick={() => setHideFailed((v) => !v)}>
            {tr('隐藏超时', 'Hide failed')}
          </Chip>
        </div>
        <div className="sheet-list" role="radiogroup" aria-label={tr('节点', 'Nodes')}>
          {list.length === 0 && <Empty title={tr('没有符合条件的节点', 'No matching node')} />}
          {list.map((f) => {
            const chosen = f.variants.find((v) => v.name === group.now);
            const node = chosen?.name ?? f.primary;
            const item = proxies[node];
            const delay = resolveDelay(proxies, node);
            const dialer = dialers[node];
            return (
              <motion.div key={f.key} layout={order === null ? false : 'position'} layoutDependency={order} className={`node ${chosen ? 'on' : ''}`}>
                <button
                  type="button"
                  role="radio"
                  className="card-hit"
                  aria-checked={Boolean(chosen)}
                  aria-label={f.base}
                  disabled={!selectable}
                  onClick={() => !chosen && void nodes.select(name, node)}
                />
                <span className="node-mark">{chosen && <Check size={15} strokeWidth={3} />}</span>
                <div className="grow">
                  <b title={f.base}>{f.base}</b>
                  <small>{item?.now ? parseGroupName(item.now).displayName : formatProxyType(item?.type, isZh)}</small>
                  {f.variants.length > 1 && (
                    <div className="node-routes">
                      {f.variants.map((v) => (
                        <button
                          key={v.name}
                          type="button"
                          aria-pressed={v.name === group.now}
                          disabled={!selectable}
                          onClick={() => void nodes.select(name, v.name)}
                        >
                          {v.tag ?? tr('默认', 'Default')}
                          <i style={{ color: delayColor(resolveDelay(proxies, v.name)) }}>{formatDelayText(resolveDelay(proxies, v.name), isZh)}</i>
                        </button>
                      ))}
                    </div>
                  )}
                </div>
                {dialer && (
                  <button
                    type="button"
                    className="node-via"
                    disabled={!onDialer}
                    title={tr(`前置代理：${dialer.now}`, `Upstream: ${dialer.now}`)}
                    onClick={() => onDialer?.(dialer)}
                  >
                    <SlidersHorizontal size={13} />
                    <span className="clip">{dialer.now}</span>
                  </button>
                )}
                <button
                  type="button"
                  className="delay"
                  title={tr('测试这个节点', 'Test this node')}
                  style={{ color: delayColor(delay) }}
                  onClick={() => void nodes.testNode(node)}
                >
                  {testing.includes(node) ? <Spinner /> : formatDelayText(delay, isZh)}
                </button>
              </motion.div>
            );
          })}
        </div>
      </motion.section>
    </motion.div>,
    document.body,
  );
}
