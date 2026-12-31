import { useAtomValue } from 'jotai';
import { useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Button, Field, Modal, Select } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, attempt } from '~/store/app';

export function RuleDialog({ rule = '', note = '', onClose, onDone }: { rule?: string; note?: string; onClose: () => void; onDone?: () => void }) {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const [text, setText] = useState(rule);
  const [slots, setSlots] = useState<string[]>([]);
  const [slot, setSlot] = useState('');
  const [priority, setPriority] = useState('100');
  const [memo, setMemo] = useState(note);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    void caliboxApi.getRouteSlots(api).then(
      (res) => {
        setSlots(res.slots ?? []);
        setSlot((prev) => prev || res.slots?.[0] || '');
      },
      () => {},
    );
  }, [api]);

  const submit = async () => {
    setBusy(true);
    const ok = await attempt(
      () =>
        caliboxApi.createRouteRule(api, {
          rule: text.trim(),
          slot: slot || 'default',
          priority: Number.parseInt(priority, 10) || 100,
          note: memo.trim() || undefined,
          enabled: true,
        }),
      t('Rule added'),
    );
    setBusy(false);
    if (!ok) return;
    onDone?.();
    onClose();
  };

  return (
    <Modal
      title={t('Add a rule')}
      onClose={onClose}
      footer={
        <>
          <Button onClick={onClose}>{t('Cancel')}</Button>
          <Button kind="primary" busy={busy} disabled={!text.trim()} onClick={() => void submit()}>
            {t('Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <Field label={t('Rule: type,value,target')}>
          <input className="input mono" placeholder="DOMAIN-SUFFIX,example.com,DIRECT" value={text} onChange={(e) => setText(e.target.value)} />
        </Field>
        <div className="pair">
          <Field label={t('Slot')}>
            <Select
              className="wide"
              label={t('Position')}
              value={slot}
              onChange={setSlot}
              options={(slots.length ? slots : ['default']).map((s) => ({ value: s, label: s }))}
            />
          </Field>
          <Field label={t('Priority, lower first')}>
            <input className="input num" type="number" value={priority} onChange={(e) => setPriority(e.target.value)} />
          </Field>
        </div>
        <Field label={t('Note (optional)')}>
          <input className="input" value={memo} onChange={(e) => setMemo(e.target.value)} />
        </Field>
      </div>
    </Modal>
  );
}
