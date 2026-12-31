import { useAtomValue } from 'jotai';
import { X, Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { BASE, LEAVE, SETTLE, useTiming } from '~/app/motion';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import { foldRelayNodesAtom } from '~/store/app';
import { hideFailedAtom, nodeSortAtom } from '~/store/nodes';
import type { DialerInfo } from '~/types/calibox';
import { formatProxyType } from '~/utils/format';
import { listNodes } from '~/utils/nodeList';
import { REGIONS, regionName, regionOf } from '~/utils/regions';
import { parseGroupName } from '~/utils/relayNames';
import { DialerDialog } from './Dialers';
import { NodeGrid } from './NodeGrid';
import { NodeName } from './NodeName';
import { Button, Chip, Empty, keepFocus, SearchBox, useLayer } from './ui';

export function NodeSheet({ name, nodes, onClose }: { name: string; nodes: Nodes; onClose: () => void }) {
  const { t, lang } = useI18n();
  const { proxies, testing } = nodes;
  const fold = useAtomValue(foldRelayNodesAtom);
  const sort = useAtomValue(nodeSortAtom);
  const hideFailed = useAtomValue(hideFailedAtom);
  const [query, setQuery] = useState('');
  const [region, setRegion] = useState('');
  const [editing, setEditing] = useState<DialerInfo | null>(null);
  useLayer(onClose);
  const box = useRef<HTMLElement>(null);
  useEffect(() => box.current?.focus({ preventScroll: true }), []);
  const fade = useTiming({ duration: BASE });

  const group = proxies?.[name];
  const regions = useMemo(() => {
    const found = new Set((group?.all ?? []).map(regionOf));
    return REGIONS.filter((r) => found.has(r));
  }, [group?.all]);
  const list = useMemo(
    () => (group && proxies ? listNodes(group.all ?? [], proxies, { query: query.trim(), region, sort, hideFailed, fold }) : []),
    [group, proxies, query, region, sort, hideFailed, fold],
  );

  if (!group || !proxies) return null;
  const busy = testing.has(name);

  return createPortal(
    <motion.div
      className="backdrop side-sheet"
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      exit={{ opacity: 0, pointerEvents: 'none', transition: fade }}
      transition={fade}
      onClick={(e) => e.target === e.currentTarget && onClose()}
    >
      <motion.section
        ref={box}
        tabIndex={-1}
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-label={name}
        onKeyDown={keepFocus}
        initial={{ x: 480 }}
        animate={{ x: 0 }}
        exit={{ x: 480, transition: LEAVE }}
        transition={SETTLE}
      >
        <header>
          <div className="grow">
            <h2 className="clip">
              <NodeName name={parseGroupName(name).displayName} group size={18} />
            </h2>
            <small className="muted clip">
              {formatProxyType(group.type, t)} · {t('{0} nodes', group.all?.length ?? 0)}
            </small>
          </div>
          <Button kind="primary" busy={busy} onClick={() => void nodes.testGroup(name)}>
            {!busy && <Zap size={16} />}
            {t('Test')}
          </Button>
          <Button kind="quiet" icon={t('Close')} onClick={onClose}>
            <X size={20} />
          </Button>
        </header>
        <div className="sheet-tools">
          <SearchBox value={query} placeholder={t('Search nodes')} onChange={setQuery} />
        </div>
        {regions.length > 1 && (
          <div className="chips">
            {regions.map((r) => (
              <Chip key={r} on={region === r} onClick={() => setRegion(region === r ? '' : r)}>
                {regionName(r, lang)}
              </Chip>
            ))}
          </div>
        )}
        <div className="sheet-list">
          {list.length === 0 ? (
            <Empty title={t('No matching node')} />
          ) : (
            <NodeGrid group={group} list={list} nodes={nodes} onDialer={setEditing} />
          )}
        </div>
      </motion.section>
      <AnimatePresence>{editing && <DialerDialog info={editing} onClose={() => setEditing(null)} onChange={nodes.load} />}</AnimatePresence>
    </motion.div>,
    document.body,
  );
}
