import { useAtomValue } from 'jotai';
import { useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Button, Field, Modal } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, attempt } from '~/store/app';

export function RuleDialog({ rule = '', note = '', onClose, onDone }: { rule?: string; note?: string; onClose: () => void; onDone?: () => void }) {
  const { tr } = useI18n();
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
      tr('规则已添加', 'Rule added'),
    );
    setBusy(false);
    if (!ok) return;
    onDone?.();
    onClose();
  };

  return (
    <Modal
      title={tr('添加规则', 'Add a rule')}
      onClose={onClose}
      footer={
        <>
          <Button onClick={onClose}>{tr('取消', 'Cancel')}</Button>
          <Button kind="primary" disabled={busy || !text.trim()} onClick={() => void submit()}>
            {tr('添加', 'Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        <Field label={tr('规则：类型,内容,出口', 'Rule: type,value,target')}>
          <input className="input mono" placeholder="DOMAIN-SUFFIX,example.com,DIRECT" value={text} onChange={(e) => setText(e.target.value)} />
        </Field>
        <div className="pair">
          <Field label={tr('插入位置', 'Slot')}>
            <select className="select" value={slot} onChange={(e) => setSlot(e.target.value)}>
              {(slots.length ? slots : ['default']).map((s) => (
                <option key={s} value={s}>
                  {s}
                </option>
              ))}
            </select>
          </Field>
          <Field label={tr('优先级，小的在前', 'Priority, lower first')}>
            <input className="input num" type="number" value={priority} onChange={(e) => setPriority(e.target.value)} />
          </Field>
        </div>
        <Field label={tr('备注（可不填）', 'Note (optional)')}>
          <input className="input" value={memo} onChange={(e) => setMemo(e.target.value)} />
        </Field>
      </div>
    </Modal>
  );
}
