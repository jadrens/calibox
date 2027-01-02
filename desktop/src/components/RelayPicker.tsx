import { Check, Zap } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { createPortal } from 'react-dom';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import type { ProxyItem } from '~/types/calibox';
import { delayColor, formatLayer, resolveDelay } from '~/utils/format';
import { type FoldedNodeGroup, firstHop } from '~/utils/relayNames';
import { Delay } from './Delay';
import { NodeName } from './NodeName';
import { TypeLabel } from './TypeLabel';
import { Button, Popup } from './ui';

/** The node is kept as it was when opened, so that rows stay in place while delays come in. */
export type RelayPick = { at: { x: number; y: number; width: number }; node: FoldedNodeGroup };

type Props = { group: ProxyItem; nodes: Nodes; onClose: () => void };

function RelayBox({ pick, group, nodes, onClose }: Props & { pick: RelayPick }) {
  const { t } = useI18n();
  const proxies = nodes.proxies ?? {};
  const { base, variants } = pick.node;
  const waiting = nodes.testing.has(group.name);
  const test = (name: string) => {
    if (!nodes.testing.has(name)) void nodes.testNode(name);
  };
  const relays = variants.filter((v) => v.tag !== null).length;

  return (
    <Popup at={pick.at} role="dialog" label={base} className={`relays ${variants.length > 3 ? 'wide' : ''}`} onClose={onClose}>
      <header>
        <div className="grow">
          <b className="clip">
            <NodeName name={base} />
          </b>
          <small className="muted">{t('{0} relays', relays)}</small>
        </div>
        <Button
          small
          busy={waiting || variants.some((v) => nodes.testing.has(v.name))}
          onClick={() => {
            for (const v of variants) test(v.name);
          }}
        >
          {!waiting && !variants.some((v) => nodes.testing.has(v.name)) && <Zap size={14} />}
          {t('Test')}
        </Button>
      </header>
      <div className="relay-list" role="radiogroup" aria-label={base}>
        {variants.map((v) => {
          const on = v.name === group.now;
          const delay = resolveDelay(proxies, v.name);
          const health = nodes.health?.[v.name];
          const hop = firstHop(proxies, nodes.dialers, v.name);
          const layer = formatLayer(proxies[v.name]);
          return (
            <div
              key={v.name}
              className={`relay ${on ? 'on' : ''}`}
              onContextMenu={(e) => {
                e.preventDefault();
                test(v.name);
              }}
            >
              <button
                type="button"
                role="radio"
                className="card-hit"
                aria-checked={on}
                aria-label={v.tag ?? t('No relay')}
                title={v.name}
                onClick={() => {
                  onClose();
                  if (!on) void nodes.select(group.name, v.name);
                }}
              />
              <div className="node-line">
                <b className="node-name grow">{v.tag ? <NodeName name={v.tag} /> : t('No relay')}</b>
                {health && health.samples >= 2 && <small className="num">{health.successRate}%</small>}
                {on && <Check size={14} strokeWidth={3} className="relay-mark" />}
              </div>
              <div className="node-line">
                <small title={hop?.name}>
                  <TypeLabel type={hop?.type} transport={hop?.transport} />
                </small>
                {layer && <span className="node-layer">{layer}</span>}
                <button
                  type="button"
                  className="node-delay"
                  title={t('Test')}
                  style={{ color: delayColor(delay) }}
                  onClick={() => test(v.name)}
                >
                  <Delay busy={nodes.testing.has(v.name)} waiting={waiting} delay={delay} />
                </button>
              </div>
            </div>
          );
        })}
      </div>
    </Popup>
  );
}

export function RelayPicker({ pick, ...rest }: Props & { pick: RelayPick | null }) {
  return createPortal(<AnimatePresence>{pick && <RelayBox pick={pick} {...rest} />}</AnimatePresence>, document.body);
}
