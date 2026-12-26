import { useAtomValue } from 'jotai';
import { useMemo } from 'react';
import { appSettingsAtom } from '~/store/app';

const zh = (cn: string, _en: string) => cn;
const en = (_cn: string, text: string) => text;

export function useI18n() {
  const isZh = useAtomValue(appSettingsAtom).language.toLowerCase().startsWith('zh');
  return useMemo(() => ({ isZh, tr: isZh ? zh : en }), [isZh]);
}
