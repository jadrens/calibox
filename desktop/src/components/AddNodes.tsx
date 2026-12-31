import { useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Field, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { attempt, notify, refreshAll } from '~/store/app';
import type { ProfileMeta } from '~/types/ipc';

/** Adds nodes from pasted share links to a profile. */
export function AddNodesDialog({ profile, onClose }: { profile: ProfileMeta; onClose: () => void }) {
  const { t } = useI18n();
  const [links, setLinks] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async () => {
    setBusy(true);
    const added = await attempt(() => tauriApi.addProfileNodes(profile.id, links));
    setBusy(false);
    if (!added) return;
    const count = added.nodes.length;
    notify(added.group ? t('Added {0} nodes to {1}', count, added.group) : t('Added {0} nodes', count), 'success');
    if (added.warnings.length > 0) notify(added.warnings.join('\n'), 'error');
    refreshAll();
    onClose();
  };

  return (
    <Modal
      title={t('Add nodes to {0}', profile.name)}
      onClose={onClose}
      footer={
        <>
          <Button disabled={busy} onClick={onClose}>
            {t('Cancel')}
          </Button>
          <Button kind="primary" busy={busy} disabled={!links.trim()} onClick={() => void submit()}>
            {busy ? t('Please wait…') : t('Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <Field label={t('Share links, one per line')}>
          <textarea
            className="input"
            style={{ height: 160 }}
            spellCheck={false}
            placeholder="vless://…"
            value={links}
            onChange={(e) => setLinks(e.target.value)}
          />
        </Field>
        <p role="alert" style={{ color: 'var(--warning)' }}>
          {t('The profile is rewritten, so all comments in it will be lost.')}
          {profile.source === 'subscription' && ` ${t('The next subscription update also removes the added nodes.')}`}
        </p>
      </div>
    </Modal>
  );
}
