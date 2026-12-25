import { describe, expect, it } from 'bun:test';
import { computeThemeTokens, normalizeHexColor } from '~/styles/palette';

describe('palette', () => {
  it('normalizes 3-char and 6-char hex colors', () => {
    expect(normalizeHexColor('#abc')).toBe('#AABBCC');
    expect(normalizeHexColor('1f2e3d')).toBe('#1F2E3D');
    expect(normalizeHexColor('not-a-color')).toBeNull();
  });

  it('computes light, dark, and AMOLED pureBlack tokens', () => {
    const light = computeThemeTokens('calibox', false);
    const dark = computeThemeTokens('calibox', true);
    const amoled = computeThemeTokens('calibox', true, { pureBlack: true });
    expect(light.surface).toBe('#ffffff');
    expect(dark.bg).not.toBe('#000000');
    expect(amoled.bg).toBe('#000000');
  });
});
