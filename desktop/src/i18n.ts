import { useAtomValue } from 'jotai';
import { useEffect, useMemo, useSyncExternalStore } from 'react';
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

type Catalog = Record<string, string>;

const LOADERS: Partial<Record<Language, () => Promise<{ default: Catalog }>>> = {
  'zh-CN': () => import('~/locales/zh-CN.json'),
  'zh-TW': () => import('~/locales/zh-TW.json'),
  ja: () => import('~/locales/ja.json'),
  ru: () => import('~/locales/ru.json'),
};

/** The desktop backend reads the same files. The keys are the English texts. */
const CATALOGS: Partial<Record<Language, Catalog>> = {};
const IN_FLIGHT = new Map<Language, Promise<void>>();
const listeners = new Set<() => void>();
let catalogRevision = 0;

function subscribeCatalog(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function getCatalogRevision(): number {
  return catalogRevision;
}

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

export function isLanguageLoaded(lang: Language): boolean {
  return lang === 'en-US' || Boolean(CATALOGS[lang]);
}

export function ensureLanguage(lang: Language): Promise<void> {
  if (isLanguageLoaded(lang)) return Promise.resolve();
  const pending = IN_FLIGHT.get(lang);
  if (pending) return pending;
  const loader = LOADERS[lang];
  if (!loader) return Promise.resolve();
  const job = loader()
    .then((mod) => {
      CATALOGS[lang] = mod.default;
      translators.delete(lang);
      catalogRevision += 1;
      for (const listener of listeners) listener();
    })
    .finally(() => {
      IN_FLIGHT.delete(lang);
    });
  IN_FLIGHT.set(lang, job);
  return job;
}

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
  const revision = useSyncExternalStore(subscribeCatalog, getCatalogRevision, getCatalogRevision);
  useEffect(() => {
    void ensureLanguage(lang);
  }, [lang]);
  return useMemo(() => {
    void revision;
    return { lang, t: translator(lang) };
  }, [lang, revision]);
}
