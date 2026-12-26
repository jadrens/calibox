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
    expect(computeThemeTokens('calibox', true).surface).not.toBe('#000000');
    expect(computeThemeTokens('calibox', true, { pureBlack: true }).surface).toBe('#000000');
  });

  it('meets WCAG 4.5:1 body contrast for all text across all presets', () => {
    for (const preset of ACCENT_PRESETS) {
      for (const [dark, pureBlack] of [
        [false, false],
        [true, false],
        [true, true],
      ] as const) {
        const t = computeThemeTokens(preset.id, dark, { pureBlack });
        for (const bg of [t.surface, t.surfaceContainerLow, t.surfaceContainer, t.surfaceContainerHigh]) {
          expect(contrastRatio(t.onSurface, bg)).toBeGreaterThanOrEqual(4.5);
          expect(contrastRatio(t.onSurfaceVariant, bg)).toBeGreaterThanOrEqual(4.5);
        }
        expect(contrastRatio(t.primary, t.surface)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onPrimary, t.primary)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onPrimaryContainer, t.primaryContainer)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.onSecondaryContainer, t.secondaryContainer)).toBeGreaterThanOrEqual(4.5);
        expect(contrastRatio(t.inverseOnSurface, t.inverseSurface)).toBeGreaterThanOrEqual(4.5);
      }
    }
  });
});
