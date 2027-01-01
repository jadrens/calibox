import { useRef } from 'react';
import { useI18n } from '~/i18n';
import { formatDelayText } from '~/utils/format';
import { Spinner } from './ui';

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
