import { useAtomValue } from 'jotai';
import { appSettingsAtom } from '~/store/app';
import en from './en.json';
import zh from './zh.json';

type Dict = Record<string, string>;

const DICTS: Record<'en' | 'zh', Dict> = { en, zh };

export function resolveLanguage(pref: string | undefined): 'en' | 'zh' {
  if (pref === 'en' || pref === 'zh') return pref;
  if (typeof navigator !== 'undefined' && navigator.language.toLowerCase().startsWith('zh')) {
    return 'zh';
  }
  return 'en';
}

export function translate(
  lang: 'en' | 'zh',
  key: string,
  fallback?: string,
  vars?: Record<string, string | number>
): string {
  let text = DICTS[lang][key] ?? DICTS.en[key] ?? fallback ?? key;
  if (vars) {
    for (const [k, v] of Object.entries(vars)) {
      text = text.replaceAll(`{{${k}}}`, String(v));
    }
  }
  return text;
}

export function useI18n(): {
  t: (key: string, fallback?: string, vars?: Record<string, string | number>) => string;
  lang: 'en' | 'zh';
} {
  const settings = useAtomValue(appSettingsAtom);
  const lang = resolveLanguage(settings.language);
  return {
    lang,
    t: (key: string, fallback?: string, vars?: Record<string, string | number>) =>
      translate(lang, key, fallback, vars),
  };
}
