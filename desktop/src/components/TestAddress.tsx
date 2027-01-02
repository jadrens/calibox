import { Globe, Pencil } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { useState } from 'react';
import { useSettings } from '~/app/useSettings';
import { useI18n } from '~/i18n';
import { Button, Field, Modal, Select } from './ui';

/** All of them answer with an empty page. The last one is in China, for lines that stay there. */
const ADDRESSES = [
  ['Google', 'https://www.gstatic.com/generate_204'],
  ['Cloudflare', 'https://cp.cloudflare.com/generate_204'],
  ['YouTube', 'https://www.youtube.com/generate_204'],
  ['Xiaomi', 'http://connect.rom.miui.com/generate_204'],
] as const;

function isHttpUrl(text: string): boolean {
  const url = URL.canParse(text) ? new URL(text) : null;
  return url !== null && /^https?:$/.test(url.protocol) && !url.username && !url.password;
}

function CustomAddress({ url, onSave, onClose }: { url: string; onSave: (url: string) => void; onClose: () => void }) {
  const { t } = useI18n();
  const [text, setText] = useState(url);
  const valid = isHttpUrl(text.trim());
  const save = () => {
    if (!valid) return;
    onSave(text.trim());
    onClose();
  };
  return (
    <Modal
      title={t('Speed test address')}
      onClose={onClose}
      footer={
        <Button kind="primary" disabled={!valid} onClick={save}>
          {t('Save')}
        </Button>
      }
    >
      <div className="stack">
        <p className="muted">{t('Delays are measured to this address, through each node.')}</p>
        <Field label={t('Address')}>
          <input className="input" value={text} onChange={(e) => setText(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && save()} />
        </Field>
        {!valid && <small className="muted">{t('Enter an address that starts with http:// or https://')}</small>}
      </div>
    </Modal>
  );
}

/** Where delays are measured to. */
export function TestAddress() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const [editing, setEditing] = useState(false);
  const url = settings.delayTestUrl;
  const save = (delayTestUrl: string) => void update({ delayTestUrl });
  const own = ADDRESSES.every(([, address]) => address !== url);
  return (
    <>
      <Select
        value={own ? 'custom' : url}
        label={t('Speed test address')}
        onChange={(next) => (next === 'edit' ? setEditing(true) : save(next))}
        options={[
          ...ADDRESSES.map(([name, address]) => ({ value: address as string, label: name, icon: Globe })),
          ...(own ? [{ value: 'custom', label: URL.canParse(url) ? new URL(url).host : url, icon: Globe }] : []),
          { value: 'edit', label: t('Custom…'), icon: Pencil },
        ]}
      />
      <AnimatePresence>{editing && <CustomAddress key="address" url={url} onSave={save} onClose={() => setEditing(false)} />}</AnimatePresence>
    </>
  );
}
