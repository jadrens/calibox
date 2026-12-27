import { useAtomValue } from 'jotai';
import { useMemo } from 'react';
import ja from '~/locales/ja.json';
import ru from '~/locales/ru.json';
import zhCN from '~/locales/zh-CN.json';
import zhTW from '~/locales/zh-TW.json';
import { appSettingsAtom } from '~/store/app';

/** Translates an English text. `{0}`, `{1}`… stand for the arguments. */
export type Translate = (text: string, ...args: Array<string | number>) => string;

export const LANGUAGES = [
  { id: 'zh-CN', name: '简体中文' },
  { id: 'zh-TW', name: '繁體中文' },
  { id: 'en-US', name: 'English' },
  { id: 'ja', name: '日本語' },
  { id: 'ru', name: 'Русский' },
] as const;

export type Language = (typeof LANGUAGES)[number]['id'];

/** The desktop backend reads the same files. The keys are the English texts. */
const CATALOGS: Partial<Record<Language, Record<string, string>>> = { 'zh-CN': zhCN, 'zh-TW': zhTW, ja, ru };

/** Marks a text that is translated later. */
export const msg = (text: string): string => text;

export function resolveLanguage(setting: string, system: readonly string[] = navigator.languages): Language {
  for (const tag of setting === 'system' ? system : [setting]) {
    const [base, ...rest] = tag.toLowerCase().split(/[-_]/);
    if (base === 'zh') return rest.some((part) => ['hant', 'tw', 'hk', 'mo'].includes(part)) ? 'zh-TW' : 'zh-CN';
    const found = LANGUAGES.find(({ id }) => id.split('-')[0] === base);
    if (found) return found.id;
  }
  return 'en-US';
}

const translators = new Map<Language, Translate>();

export function translator(lang: Language): Translate {
  const known = translators.get(lang);
  if (known) return known;
  const catalog = CATALOGS[lang];
  const t: Translate = (text, ...args) =>
    (catalog?.[text] ?? text).replace(/\{(\d+)\}/g, (_, i) => String(args[Number(i)] ?? ''));
  translators.set(lang, t);
  return t;
}

export function useI18n(): { lang: Language; t: Translate } {
  const lang = resolveLanguage(useAtomValue(appSettingsAtom).language);
  return useMemo(() => ({ lang, t: translator(lang) }), [lang]);
}
