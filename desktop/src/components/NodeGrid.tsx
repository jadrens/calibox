import { ChevronDown } from 'lucide-react';
import { memo, type MouseEvent, startTransition, useEffect, useRef, useState } from 'react';
import { SLOW } from '~/app/motion';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { bestDelay, delayColor, formatDelayText, formatLayer, resolveDelay } from '~/utils/format';
import { isGroupGridEqual } from '~/utils/nodesState';
import type { FoldedNodeGroup } from '~/utils/relayNames';
import { isChained } from './Dialers';
import { NodeName } from './NodeName';
import { TypeLabel } from './TypeLabel';
import { Menu, type MenuState, Spinner } from './ui';

const isSelectable = (type: string) => !['LoadBalance', 'Relay'].includes(type);

/** About two screens of nodes. The others follow once the group has opened, so that it opens smoothly. */
const FIRST = 40;

/** A delay that was just measured settles in. The ones already known only stand there. */
export function Delay({ busy, delay, waiting }: { busy: boolean; delay: number | null; waiting?: boolean }) {
  const { t } = useI18n();
  const measured = useRef(false);
  if (busy || waiting) measured.current = true;
  if (busy) return <Spinner />;
  const text = formatDelayText(delay, t);
  return (
    <span key={waiting ? 'waiting' : 'done'} className={waiting ? 'waiting' : measured.current ? 'settle' : ''}>
      {text}
    </span>
  );
}

type NodeGridProps = {
  group: ProxyItem;
  list: FoldedNodeGroup[];
  nodes: Nodes;
  onDialer: (info: DialerInfo) => void;
};

function areNodeGridPropsEqual(prev: NodeGridProps, next: NodeGridProps): boolean {
  if (
    prev.group !== next.group ||
    prev.list !== next.list ||
    prev.onDialer !== next.onDialer ||
    prev.nodes.health !== next.nodes.health ||
    prev.nodes.select !== next.nodes.select ||
    prev.nodes.testNode !== next.nodes.testNode
  ) {
    return false;
  }
  if (prev.nodes === next.nodes) return true;
  if (prev.nodes.testing.has(prev.group.name) !== next.nodes.testing.has(next.group.name)) return false;
  return isGroupGridEqual(
    next.group,
    next.list,
    prev.nodes.proxies ?? {},
    next.nodes.proxies ?? {},
    prev.nodes.dialers,
    next.nodes.dialers,
    prev.nodes.testing,
    next.nodes.testing,
  );
}

export const NodeGrid = memo(function NodeGrid({
  group,
  list,
  nodes,
  onDialer,
}: NodeGridProps) {
  const { t } = useI18n();
  const [menu, setMenu] = useState<MenuState | null>(null);
  const proxies = nodes.proxies ?? {};
  const selectable = isSelectable(group.type);
  const waiting = nodes.testing.has(group.name);
  const chosenAt = list.findIndex((f) => f.variants.some((v) => v.name === group.now));
  const [all, setAll] = useState(false);
  useEffect(() => {
    const rest = setTimeout(() => startTransition(() => setAll(true)), SLOW * 1000 + 60);
    return () => clearTimeout(rest);
  }, []);
  // The chosen node is always there, as the page can scroll to it.
  const drawn = all ? list : list.slice(0, Math.max(FIRST, chosenAt + 1));

  const openVariants = (e: MouseEvent, f: FoldedNodeGroup) => {
    const box = e.currentTarget.getBoundingClientRect();
    setMenu({
      x: box.left,
      y: box.bottom + 6,
      width: Math.max(box.width, 220),
      items: f.variants.map((v) => {
        const delay = resolveDelay(proxies, v.name);
        return {
          checked: v.name === group.now,
          run: () => v.name !== group.now && nodes.select(group.name, v.name),
          label: (
            <span className="row">
              <span className="grow clip">{v.tag ?? t('No relay')}</span>
              <span className="num" style={{ color: delayColor(delay) }}>
                {formatDelayText(delay, t)}
              </span>
            </span>
          ),
        };
      }),
    });
  };

  return (
    <div className="tiles-grid" role="radiogroup" aria-label={group.name}>
      {drawn.map((f) => {
        const folded = f.variants.length > 1;
        const chosen = f.variants.find((v) => v.name === group.now);
        const node = chosen?.name ?? f.primary;
        const item = proxies[node];
        const dialer = nodes.dialers[node];
        const health = nodes.health?.[node];
        const healthColor =
          health?.grade === 'good'
            ? 'var(--success)'
            : health?.grade === 'bad'
              ? 'var(--danger)'
              : 'var(--warning)';
        const layer = formatLayer(item);
        const targets = folded && !chosen ? f.variants.map((v) => v.name) : [node];
        const delay = bestDelay(proxies, targets);
        const busy = targets.some((n) => nodes.testing.has(n));
        const test = () => {
          if (!busy) for (const n of targets) void nodes.testNode(n);
        };
        return (
          <div
            key={f.key}
            className={`node ${chosen ? 'on' : ''} ${delay === 0 ? 'failed' : ''}`}
            onContextMenu={(e) => {
              e.preventDefault();
              test();
            }}
          >
            <button
              type="button"
              role="radio"
              className="card-hit"
              aria-checked={Boolean(chosen)}
              aria-label={folded ? t('{0}, {1} variants', f.base, f.variants.length) : node}
              title={node}
              disabled={!selectable && !folded}
              onClick={(e) => {
                if (folded) openVariants(e, f);
                else if (!chosen) void nodes.select(group.name, node);
              }}
            />
            <div className="node-line">
              <b className="node-name grow">
                <NodeName name={folded ? f.base : node} group={Boolean(item?.all)} />
              </b>
              {layer && <span className="node-badge node-layer">{layer}</span>}
              {folded && (
                <span className={`node-badge ${chosen?.tag ? 'node-pick' : ''}`}>
                  <span className="clip">{chosen?.tag ?? f.variants.length}</span>
                  <ChevronDown size={11} />
                </span>
              )}
            </div>
            <div className="node-line">
              <small>
                <TypeLabel type={item?.type} transport={item?.transport} />
              </small>
              {health && health.samples >= 2 && (
                <span
                  className="node-badge num"
                  style={{ color: healthColor }}
                  title={t(
                    'Stability {0}% · P50 {1} ms · P95 {2} ms ({3} probes)',
                    health.successRate,
                    health.p50Ms ?? 0,
                    health.p95Ms ?? 0,
                    health.samples,
                  )}
                >
                  {health.successRate}%
                </span>
              )}
              {dialer && !(folded && !chosen) && (
                <button
                  type="button"
                  className={`node-via clip ${isChained(dialer) ? 'on' : ''}`}
                  disabled={dialer.locked}
                  title={t('Front hop: {0}', dialer.now)}
                  onClick={() => onDialer(dialer)}
                >
                  {isChained(dialer) ? `→ ${dialer.now}` : '⇢'}
                </button>
              )}
              <button type="button" className="node-delay" title={t('Test')} style={{ color: delayColor(delay) }} onClick={test}>
                <Delay busy={busy} waiting={waiting} delay={delay} />
              </button>
            </div>
          </div>
        );
      })}
      <Menu menu={menu} onClose={() => setMenu(null)} />
    </div>
  );
}, areNodeGridPropsEqual);
