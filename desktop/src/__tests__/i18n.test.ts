import { describe, expect, it } from 'bun:test';
import { readFileSync } from 'node:fs';
import { Glob } from 'bun';
import ts from 'typescript';
import { ensureLanguage, isLanguageLoaded, LANGUAGES, resolveLanguage, translator } from '~/i18n';
import ja from '~/locales/ja.json';
import ru from '~/locales/ru.json';
import zhCN from '~/locales/zh-CN.json';
import zhTW from '~/locales/zh-TW.json';
import { REGIONS, regionName } from '~/utils/regions';

const catalogs: Record<string, Record<string, string>> = { 'zh-CN': zhCN, 'zh-TW': zhTW, ja, ru };
const root = `${import.meta.dir}/../../`;
const read = (pattern: string) => [...new Glob(pattern).scanSync(root)].map((file) => [file, readFileSync(root + file, 'utf8')] as const);

/** The texts in `t('…')` and `msg('…')`. */
function usedInWindow(): Set<string> {
  const used = new Set<string>();
  for (const [file, text] of read('src/**/*.{ts,tsx}')) {
    if (file.includes('__tests__')) continue;
    const visit = (node: ts.Node) => {
      if (ts.isCallExpression(node) && ['t', 'msg'].includes(node.expression.getText())) {
        const collect = (arg: ts.Node) => {
          if (ts.isStringLiteralLike(arg)) used.add(arg.text);
          else if (ts.isConditionalExpression(arg)) [arg.whenTrue, arg.whenFalse].forEach(collect);
          else if (ts.isTemplateExpression(arg)) throw new Error(`${file}: ${arg.getText()} cannot be translated`);
        };
        collect(node.arguments[0]);
      }
      ts.forEachChild(node, visit);
    };
    visit(ts.createSourceFile(file, text, ts.ScriptTarget.Latest, true, file.endsWith('x') ? ts.ScriptKind.TSX : ts.ScriptKind.TS));
  }
  return used;
}

describe('translations', () => {
  const places = (text: string) => (text.match(/\{\d+\}/g) ?? []).sort();
  const window = usedInWindow();
  const backend = read('src-tauri/src/**/*.rs').map(([, text]) => text).join('\n');

  it('has every text in every language', () => {
    const inBackend = [...backend.matchAll(/\b(?:tr\(\s*[^",]+,|label\()\s*"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1]);
    expect(inBackend.length).toBeGreaterThan(15);
    for (const [lang, catalog] of Object.entries(catalogs)) {
      const missing = [...window, ...inBackend].filter((text) => !catalog[text] && !text.startsWith('{1}') && !text.startsWith('{x}'));
      expect([lang, missing]).toEqual([lang, []]);
    }
  });

  it('has no text that nothing uses', () => {
    expect(Object.keys(zhCN).filter((text) => !window.has(text) && !backend.includes(`"${text}"`))).toEqual([]);
  });

  it('keeps the places for arguments', () => {
    for (const [lang, catalog] of Object.entries(catalogs)) {
      expect(Object.keys(catalog)).toEqual(Object.keys(zhCN));
      for (const [text, translated] of Object.entries(catalog)) expect([lang, text, places(translated)]).toEqual([lang, text, places(text)]);
    }
  });

  it('follows the system or the setting', () => {
    expect(resolveLanguage('system', ['zh-Hant-HK'])).toBe('zh-TW');
    expect(resolveLanguage('system', ['de-DE', 'ja-JP'])).toBe('ja');
    expect(resolveLanguage('system', ['de-DE'])).toBe('en-US');
    expect(resolveLanguage('zh-CN', ['en'])).toBe('zh-CN');
    for (const { id } of LANGUAGES) expect(resolveLanguage(id, [])).toBe(id);
  });

  it('fills in arguments', () => {
    expect(translator('zh-CN')('{0} relays', 3)).toBe('3 个中转');
    expect(translator('en-US')('{0} relays', '{0}')).toBe('{0} relays');
  });

  it('loads non-default locale catalogs on demand and refreshes cached translators', async () => {
    expect(isLanguageLoaded('en-US')).toBe(true);
    expect(isLanguageLoaded('zh-CN')).toBe(true);
    expect(isLanguageLoaded('ja')).toBe(false);
    expect(translator('ja')('{0} relays', 3)).toBe('3 relays');

    await ensureLanguage('ja');
    expect(isLanguageLoaded('ja')).toBe(true);
    expect(translator('ja')('{0} relays', 3)).toBe(ja['{0} relays'].replace('{0}', '3'));
  });

  it('names every region', () => {
    for (const id of REGIONS) expect(regionName(id, 'ja')).not.toBe(id.toUpperCase());
    expect(regionName('jp', 'ru')).toBe('Япония');
  });
});
