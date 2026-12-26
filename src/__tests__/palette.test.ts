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

  it('uses a black background only when asked', () => {
    expect(computeThemeTokens('calibox', false).surface).toBe('#ffffff');
    expect(computeThemeTokens('calibox', true).bg).not.toBe('#000000');
    expect(computeThemeTokens('calibox', true, { pureBlack: true }).bg).toBe('#000000');
  });

  it('meets WCAG 4.5:1 body contrast for all text across all presets', () => {
    for (const preset of ACCENT_PRESETS) {
      for (const [dark, pureBlack] of [
        [false, false],
        [true, false],
        [true, true],
      ] as const) {
        const t = computeThemeTokens(preset.id, dark, { pureBlack });
        for (const bg of [t.bg, t.surface, t.surface2]) {
          expect(contrastRatio(t.text, bg)).toBeGreaterThanOrEqual(4.5);
          expect(contrastRatio(t.textMuted, bg)).toBeGreaterThanOrEqual(4.5);
        }
        expect(contrastRatio(t.accent, t.surface)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onAccent, t.accent)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onAccentSoft, t.accentSoft)).toBeGreaterThanOrEqual(4.5);
      }
    }
  });
});
