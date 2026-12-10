import { describe, expect, it } from 'bun:test';
import { computeThemeTokens, normalizeHexColor, resolveAccentSeed } from './palette';

describe('palette helpers', () => {
  it('normalizes 3-digit and 6-digit hex strings and rejects invalid inputs', () => {
    expect(normalizeHexColor('#abc')).toBe('#AABBCC');
    expect(normalizeHexColor('1e88e5')).toBe('#1E88E5');
    expect(normalizeHexColor('  #00ff99  ')).toBe('#00FF99');
    expect(normalizeHexColor('')).toBeNull();
    expect(normalizeHexColor('#12345')).toBeNull();
    expect(normalizeHexColor('not-a-color')).toBeNull();
    expect(normalizeHexColor(null)).toBeNull();
  });

  it('resolves custom accent hex when preset is custom and valid, otherwise falls back', () => {
    expect(resolveAccentSeed('custom', '#22cc88')).toBe('#22CC88');
    expect(resolveAccentSeed('custom', 'bad-hex')).toBe('#E86A28');
    expect(resolveAccentSeed('ocean', '#22cc88')).toBe('#2563EB');
    expect(resolveAccentSeed('nonexistent')).toBe('#E86A28');
  });

  it('computes borderless tonal tokens for light and standard dark modes', () => {
    const light = computeThemeTokens('ocean', false);
    expect(light.surface).toBe('#ffffff');
    expect(light.cardBorder).toBe('transparent');
    expect(light.bg).not.toBe(light.surface);
    expect(light.surface2).not.toBe(light.surface3);

    const dark = computeThemeTokens('ocean', true, { pureBlack: false });
    expect(dark.cardBorder).toBe('transparent');
    expect(dark.bg).not.toBe('#000000');
    expect(dark.surface).not.toBe(dark.bg);
  });

  it('computes AMOLED pure black tokens when dark and pureBlack is enabled', () => {
    const amoled = computeThemeTokens('custom', true, {
      pureBlack: true,
      customAccentHex: '#10B981',
    });
    expect(amoled.bg).toBe('#000000');
    expect(amoled.surfaceLow).toBe('#050505');
    expect(amoled.cardBorder).toContain('color-mix');

    const lightWithPureBlackFlag = computeThemeTokens('custom', false, {
      pureBlack: true,
      customAccentHex: '#10B981',
    });
    expect(lightWithPureBlackFlag.surface).toBe('#ffffff');
    expect(lightWithPureBlackFlag.cardBorder).toBe('transparent');
  });
});
