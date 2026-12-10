import { afterEach, describe, expect, it } from 'bun:test';
import en from './en.json';
import { resolveLanguage, translate } from './index';
import zh from './zh.json';

const originalNavigatorDescriptor = Object.getOwnPropertyDescriptor(globalThis, 'navigator');

function mockNavigatorLanguage(language: string | undefined) {
  Object.defineProperty(globalThis, 'navigator', {
    configurable: true,
    writable: true,
    value: language === undefined ? undefined : ({ language } as Navigator),
  });
}

describe('resolveLanguage', () => {
  afterEach(() => {
    if (originalNavigatorDescriptor) {
      Object.defineProperty(globalThis, 'navigator', originalNavigatorDescriptor);
    } else {
      Reflect.deleteProperty(globalThis, 'navigator');
    }
  });

  it('respects explicit en and zh preferences regardless of navigator.language', () => {
    mockNavigatorLanguage('zh-CN');
    expect(resolveLanguage('en')).toBe('en');

    mockNavigatorLanguage('en-US');
    expect(resolveLanguage('zh')).toBe('zh');
  });

  it('resolves system and undefined preferences from navigator.language', () => {
    mockNavigatorLanguage('zh-CN');
    expect(resolveLanguage('system')).toBe('zh');
    expect(resolveLanguage(undefined)).toBe('zh');

    mockNavigatorLanguage('zh-TW');
    expect(resolveLanguage('system')).toBe('zh');

    mockNavigatorLanguage('ZH-Hant');
    expect(resolveLanguage('system')).toBe('zh');

    mockNavigatorLanguage('en-US');
    expect(resolveLanguage('system')).toBe('en');

    mockNavigatorLanguage('ja-JP');
    expect(resolveLanguage('system')).toBe('en');
  });

  it('falls back to en when navigator is unavailable', () => {
    mockNavigatorLanguage(undefined);
    expect(resolveLanguage('system')).toBe('en');
  });
});

describe('translate', () => {
  it('returns localized string for en and zh', () => {
    expect(translate('en', 'nav.overview')).toBe(en['nav.overview']);
    expect(translate('zh', 'nav.overview')).toBe(zh['nav.overview']);
  });

  it('interpolates {{version}} and {{count}} variables', () => {
    expect(translate('en', 'status.connected', undefined, { version: 'v1.19.0' })).toBe(
      'Connected · v1.19.0'
    );
    expect(translate('zh', 'status.connected', undefined, { version: 'v1.19.0' })).toBe(
      '已连接 · v1.19.0'
    );
    expect(translate('en', 'rules.count', undefined, { count: 42 })).toBe('42 rules');
    expect(translate('zh', 'rules.count', undefined, { count: 42 })).toBe('42 条规则');
  });

  it('falls back to fallback argument and then to key when missing', () => {
    expect(translate('en', 'missing.key', 'Custom fallback')).toBe('Custom fallback');
    expect(
      translate('en', 'missing.key', 'Hello {{version}} ({{version}})', { version: '2.0' })
    ).toBe('Hello 2.0 (2.0)');
    expect(translate('zh', 'missing.key.no.fallback')).toBe('missing.key.no.fallback');
  });

  it('keeps placeholder variables consistent between en.json and zh.json', () => {
    const extractVars = (text: string) =>
      Array.from(text.matchAll(/\{\{(\w+)\}\}/g), (m) => m[1]).sort();

    const enDict = en as Record<string, string>;
    const zhDict = zh as Record<string, string>;
    for (const key of Object.keys(enDict)) {
      if (key in zhDict) {
        expect(extractVars(zhDict[key])).toEqual(extractVars(enDict[key]));
      }
    }
  });

  it('falls back to en dictionary when key is missing in zh', () => {
    const enDict = en as Record<string, string>;
    const tempKey = '__test.en.fallback__';
    enDict[tempKey] = 'English fallback {{count}}';
    try {
      expect(translate('zh', tempKey, 'Explicit fallback', { count: 3 })).toBe(
        'English fallback 3'
      );
    } finally {
      delete enDict[tempKey];
    }
  });
});

describe('i18n locale dictionaries', () => {
  it('maintains 1:1 key-set equality between en.json and zh.json with non-empty values', () => {
    const enKeys = Object.keys(en).sort();
    const zhKeys = Object.keys(zh).sort();

    expect(enKeys.length).toBeGreaterThan(0);
    expect(zhKeys).toEqual(enKeys);

    const enDict = en as Record<string, unknown>;
    const zhDict = zh as Record<string, unknown>;
    for (const key of enKeys) {
      const enVal = enDict[key];
      const zhVal = zhDict[key];
      expect(typeof enVal).toBe('string');
      expect(typeof zhVal).toBe('string');
      expect((enVal as string).trim().length).toBeGreaterThan(0);
      expect((zhVal as string).trim().length).toBeGreaterThan(0);
    }
  });
});
