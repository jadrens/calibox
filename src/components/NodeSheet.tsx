import { useAtomValue } from 'jotai';
import { X, Zap } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import type { Nodes } from '~/app/useNodes';
import { useI18n } from '~/i18n';
import { appSettingsAtom } from '~/store/app';
import { hideFailedAtom, nodeSortAtom } from '~/store/nodes';
import type { DialerInfo } from '~/types/calibox';
import { formatProxyType } from '~/utils/format';
import { listNodes } from '~/utils/nodeList';
import { REGIONS, regionOf } from '~/utils/regions';
import { parseGroupName } from '~/utils/relayNames';
import { DialerDialog } from './Dialers';
import { NodeGrid } from './NodeGrid';
import { NodeName } from './NodeName';
import { Button, Chip, Empty, SearchBox, Spinner, useLayer } from './ui';

export function NodeSheet({ name, nodes, onClose }: { name: string; nodes: Nodes; onClose: () => void }) {
  const { tr, isZh } = useI18n();
  const { proxies, testing } = nodes;
  const { foldRelayNodes: fold } = useAtomValue(appSettingsAtom);
  const sort = useAtomValue(nodeSortAtom);
  const hideFailed = useAtomValue(hideFailedAtom);
  const [query, setQuery] = useState('');
  const [region, setRegion] = useState('');
  const [editing, setEditing] = useState<DialerInfo | null>(null);
  useLayer(onClose);

  const group = proxies?.[name];
  const regions = useMemo(() => {
    const found = new Set((group?.all ?? []).map(regionOf));
    return REGIONS.filter((r) => found.has(r.id));
  }, [group?.all]);
  const list = useMemo(
    () => (group && proxies ? listNodes(group.all ?? [], proxies, { query: query.trim(), region, sort, hideFailed, fold }) : []),
    [group, proxies, query, region, sort, hideFailed, fold],
  );

  if (!group || !proxies) return null;
  const busy = testing.includes(name);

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
            <h2 className="clip">
              <NodeName name={parseGroupName(name).displayName} group size={18} />
            </h2>
            <small className="muted clip">
              {formatProxyType(group.type, isZh)} · {tr(`${group.all?.length ?? 0} 个节点`, `${group.all?.length ?? 0} nodes`)}
            </small>
          </div>
          <Button kind="primary" disabled={busy} onClick={() => void nodes.testGroup(name)}>
            {busy ? <Spinner /> : <Zap size={16} />}
            {tr('测速', 'Test')}
          </Button>
          <Button kind="quiet" icon={tr('关闭', 'Close')} onClick={onClose}>
            <X size={20} />
          </Button>
        </header>
        <div className="sheet-tools">
          <SearchBox value={query} placeholder={tr('搜索节点', 'Search nodes')} onChange={setQuery} />
        </div>
        {regions.length > 1 && (
          <div className="chips">
            {regions.map((r) => (
              <Chip key={r.id} on={region === r.id} onClick={() => setRegion(region === r.id ? '' : r.id)}>
                {tr(r.zh, r.en)}
              </Chip>
            ))}
          </div>
        )}
        <div className="sheet-list">
          {list.length === 0 ? (
            <Empty title={tr('没有符合条件的节点', 'No matching node')} />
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
