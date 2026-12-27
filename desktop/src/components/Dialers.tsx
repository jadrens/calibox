import { useAtomValue } from 'jotai';
import { ChevronRight } from 'lucide-react';
import { useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useI18n } from '~/i18n';
import { apiConfigAtom, attempt } from '~/store/app';
import type { DialerInfo } from '~/types/calibox';
import { NodeName } from './NodeName';
import { Button, Empty, Modal, SearchBox, Select, Tag } from './ui';

export function DialerDialog({ info, onClose, onChange }: { info: DialerInfo; onClose: () => void; onChange: () => Promise<void> }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const apply = async (action: () => Promise<unknown>) => {
    await attempt(action);
    await onChange();
    onClose();
  };
  const choices = [...new Set([info.default, ...info.groups.flatMap((g) => [g.name, ...g.all]), ...(info.candidates ?? [])])].filter(Boolean);
  return (
    <Modal
      title={t('Front hop for {0}', info.name)}
      onClose={onClose}
      footer={
        info.override && (
          <Button onClick={() => void apply(() => caliboxApi.resetDialer(api, info.name))}>{t('Use default')}</Button>
        )
      }
    >
      <div className="stack">
        <p className="muted">
          {t('Traffic goes through the front hop first, then to this node.')}
          <br />
          {t('In use: {0}', info.now)}
        </p>
        <Select
          className="wide"
          label={t('Front hop')}
          value={info.selected}
          disabled={info.locked}
          onChange={(next) => void apply(() => caliboxApi.setDialer(api, info.name, next))}
          options={choices.map((c) => ({ value: c, label: c === info.default ? t('{0} (default)', c) : c }))}
        />
      </div>
    </Modal>
  );
}

export const isChained = (d: DialerInfo) => d.override !== null || Boolean(d.now && d.now !== 'DIRECT');

export function DialersDialog({ dialers, onClose, onEdit }: { dialers: Record<string, DialerInfo>; onClose: () => void; onEdit: (info: DialerInfo) => void }) {
  const { t } = useI18n();
  const [search, setSearch] = useState('');
  const q = search.trim().toLowerCase();
  const list = Object.values(dialers)
    .filter((d) => !q || `${d.name}\n${d.now}\n${d.default}`.toLowerCase().includes(q))
    .sort((a, b) => Number(isChained(b)) - Number(isChained(a)) || a.name.localeCompare(b.name));
  return (
    <Modal wide title={t('Front hops')} onClose={onClose}>
      <div className="stack">
        <SearchBox value={search} placeholder={t('Search nodes')} onChange={setSearch} />
        {list.length === 0 && <Empty title={t('No matching node')} />}
        <div className="hops">
          {list.map((d) => (
            <button key={d.name} type="button" className="hop" disabled={d.locked} onClick={() => onEdit(d)}>
              <b className="clip">
                <NodeName name={d.name} />
              </b>
              <span className={`clip ${isChained(d) ? '' : 'muted'}`}>→ {d.now}</span>
              {d.override !== null && <Tag tone="warning">{t('Changed')}</Tag>}
              <ChevronRight size={16} className="muted" />
            </button>
          ))}
        </div>
      </div>
    </Modal>
  );
}
