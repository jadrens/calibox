import { useAtomValue } from 'jotai';
import { appSettingsAtom } from '~/store/app';
import { en } from './en';
import { zh } from './zh';

export function useI18n() {
  const settings = useAtomValue(appSettingsAtom);
  const isZh = settings.language.toLowerCase().startsWith('zh');
  const dict = isZh ? zh : en;

  const t = (key: string, fallback?: string, vars?: Record<string, string | number>) => {
    let text = dict[key] ?? fallback ?? key;
    if (vars) {
      for (const [k, v] of Object.entries(vars)) {
        text = text.replaceAll(`{{${k}}}`, String(v));
      }
    }
    return text;
  };

  return { t, isZh, lang: isZh ? 'zh-CN' : 'en-US' };
}
