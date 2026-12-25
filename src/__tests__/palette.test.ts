import { describe, expect, it } from 'bun:test';
import {
  ACCENT_PRESETS,
  computeThemeTokens,
  contrastRatio,
  normalizeHexColor,
} from '~/styles/palette';

describe('palette', () => {
  it('normalizes 3-char and 6-char hex colors', () => {
    expect(normalizeHexColor('#abc')).toBe('#AABBCC');
    expect(normalizeHexColor('1f2e3d')).toBe('#1F2E3D');
    expect(normalizeHexColor('not-a-color')).toBeNull();
  });

  it('computes neutral light grey surfaces while keeping dark and pureBlack tokens', () => {
    const light = computeThemeTokens('calibox', false);
    const dark = computeThemeTokens('calibox', true);
    const amoled = computeThemeTokens('calibox', true, { pureBlack: true });
    expect(light.surface).toBe('#ffffff');
    for (const hex of [light.bg, light.surfaceLow, light.surface2, light.border]) {
      const n = Number.parseInt(hex.slice(1), 16);
      const r = (n >> 16) & 0xff;
      const b = n & 0xff;
      expect(Math.abs(r - b)).toBeLessThanOrEqual(4);
    }
    expect(dark.bg).not.toBe('#000000');
    expect(amoled.bg).toBe('#000000');
  });

  it('meets WCAG 4.5:1 body contrast and >=3:1 secondary contrast across all presets', () => {
    for (const preset of ACCENT_PRESETS) {
      for (const [dark, pureBlack] of [
        [false, false],
        [true, false],
        [true, true],
      ] as const) {
        const t = computeThemeTokens(preset.id, dark, { pureBlack });
        for (const bg of [t.bg, t.surfaceLow, t.surface, t.surface2]) {
          expect(contrastRatio(t.text, bg)).toBeGreaterThanOrEqual(4.5);
          expect(contrastRatio(t.textMuted, bg)).toBeGreaterThanOrEqual(3.0);
        }
        expect(contrastRatio(t.onAccent, t.accent)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onAccentSoft, t.accentSoft)).toBeGreaterThanOrEqual(4.5);
      }
    }
  });
});
