import { useAtomValue } from 'jotai';
import { useCallback, useMemo } from 'react';
import { appSettingsAtom } from '~/store/app';
import { en } from './en';
import { zh } from './zh';

const isZhAtomSelector = (language: string) => language.toLowerCase().startsWith('zh');

export function useI18n() {
  const settings = useAtomValue(appSettingsAtom);
  const isZh = isZhAtomSelector(settings.language);
  const dict = isZh ? zh : en;
  const lang = isZh ? 'zh-CN' : 'en-US';

  const t = useCallback(
    (key: string, fallback?: string, vars?: Record<string, string | number>) => {
      let text = dict[key] ?? fallback ?? key;
      if (vars) {
        for (const [k, v] of Object.entries(vars)) {
          text = text.replaceAll(`{{${k}}}`, String(v));
        }
      }
      return text;
    },
    [dict],
  );

  return useMemo(() => ({ t, isZh, lang }), [t, isZh, lang]);
}
