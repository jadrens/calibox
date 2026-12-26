import { ChevronDown } from 'lucide-react';
import { type MouseEvent, useState } from 'react';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import type { DialerInfo, ProxyItem } from '~/types/calibox';
import { delayColor, formatDelayText, resolveDelay } from '~/utils/format';
import type { FoldedNodeGroup } from '~/utils/relayNames';
import { isChained } from './Dialers';
import { NodeName } from './NodeName';
import { TypeLabel } from './TypeLabel';
import { Menu, type MenuState, Spinner } from './ui';

const isSelectable = (type: string) => !['LoadBalance', 'Relay'].includes(type);

export function NodeGrid({
  group,
  list,
  nodes,
  onDialer,
}: {
  group: ProxyItem;
  list: FoldedNodeGroup[];
  nodes: Nodes;
  onDialer: (info: DialerInfo) => void;
}) {
  const { tr, isZh } = useI18n();
  const [menu, setMenu] = useState<MenuState | null>(null);
  const proxies = nodes.proxies ?? {};
  const selectable = isSelectable(group.type);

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
              <span className="grow clip">{v.tag ?? tr('不中转', 'No relay')}</span>
              <span className="num" style={{ color: delayColor(delay) }}>
                {formatDelayText(delay, isZh)}
              </span>
            </span>
          ),
        };
      }),
    });
  };

  return (
    <div className="tiles-grid" role="radiogroup" aria-label={group.name}>
      {list.map((f) => {
        const folded = f.variants.length > 1;
        const chosen = f.variants.find((v) => v.name === group.now);
        const node = chosen?.name ?? f.primary;
        const item = proxies[node];
        const delay = folded && !chosen ? null : resolveDelay(proxies, node);
        const dialer = nodes.dialers[node];
        const targets = folded && !chosen ? f.variants.map((v) => v.name) : [node];
        const busy = targets.some((n) => nodes.testing.includes(n));
        const test = () => {
          if (!busy) for (const n of targets) void nodes.testNode(n);
        };
        return (
          <div key={f.key} className={`node ${chosen ? 'on' : ''} ${delay === 0 ? 'failed' : ''}`}>
            <button
              type="button"
              role="radio"
              className="card-hit"
              aria-checked={Boolean(chosen)}
              aria-label={folded ? tr(`${f.base}，${f.variants.length} 个中转`, `${f.base}, ${f.variants.length} variants`) : node}
              title={node}
              disabled={!selectable && !folded}
              onClick={(e) => {
                if (folded) openVariants(e, f);
                else if (!chosen) void nodes.select(group.name, node);
              }}
              onContextMenu={(e) => {
                e.preventDefault();
                test();
              }}
            />
            <div className="node-line">
              <b className="clip grow">
                <NodeName name={folded ? f.base : node} group={Boolean(item?.all)} />
              </b>
              {folded && chosen?.tag && <span className="node-pick clip">{chosen.tag}</span>}
              {folded && (
                <span className="node-badge">
                  {f.variants.length}
                  <ChevronDown size={11} />
                </span>
              )}
              {!folded && item?.udp && !item.all && <span className="node-badge">UDP</span>}
            </div>
            <div className="node-line">
              <small>
                <TypeLabel type={item?.type} />
              </small>
              {dialer && !(folded && !chosen) && (
                <button
                  type="button"
                  className={`node-via clip ${isChained(dialer) ? 'on' : ''}`}
                  disabled={dialer.locked}
                  title={tr(`前置代理：${dialer.now}`, `Front hop: ${dialer.now}`)}
                  onClick={() => onDialer(dialer)}
                >
                  {isChained(dialer) ? `→ ${dialer.now}` : '⇢'}
                </button>
              )}
              <button type="button" className="node-delay" title={tr('测速', 'Test')} style={{ color: delayColor(delay) }} onClick={test}>
                {busy ? <Spinner /> : formatDelayText(delay, isZh)}
              </button>
            </div>
          </div>
        );
      })}
      <Menu menu={menu} onClose={() => setMenu(null)} />
    </div>
  );
}
