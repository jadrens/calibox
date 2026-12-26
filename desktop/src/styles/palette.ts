import { argbFromHex, Hct, hexFromArgb, SchemeTonalSpot } from '@material/material-color-utilities';

export interface AccentPreset {
  id: string;
  nameEn: string;
  nameZh: string;
  seed: string;
}

export interface ThemePaletteOptions {
  pureBlack?: boolean;
  customAccentHex?: string | null;
}

const ROLES = [
  'primary',
  'onPrimary',
  'primaryContainer',
  'onPrimaryContainer',
  'secondaryContainer',
  'onSecondaryContainer',
  'tertiaryContainer',
  'onTertiaryContainer',
  'surface',
  'surfaceContainerLowest',
  'surfaceContainerLow',
  'surfaceContainer',
  'surfaceContainerHigh',
  'surfaceContainerHighest',
  'onSurface',
  'onSurfaceVariant',
  'outline',
  'outlineVariant',
  'inverseSurface',
  'inverseOnSurface',
  'inversePrimary',
] as const;

export type ThemeTokens = Record<(typeof ROLES)[number], string>;

export const ACCENT_PRESETS: AccentPreset[] = [
  { id: 'calibox', nameEn: 'Blue', nameZh: '蓝', seed: '#2563EB' },
  { id: 'teal', nameEn: 'Teal', nameZh: '青', seed: '#0D9488' },
  { id: 'green', nameEn: 'Green', nameZh: '绿', seed: '#16A34A' },
  { id: 'violet', nameEn: 'Violet', nameZh: '紫', seed: '#7C3AED' },
  { id: 'rose', nameEn: 'Rose', nameZh: '红', seed: '#E11D48' },
  { id: 'orange', nameEn: 'Orange', nameZh: '橙', seed: '#D95D24' },
];

const HEX_3_RE = /^[0-9a-f]{3}$/i;
const HEX_6_RE = /^[0-9a-f]{6}$/i;

export function normalizeHexColor(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const trimmed = raw.trim().replace(/^#/, '');
  if (HEX_3_RE.test(trimmed)) {
    return `#${trimmed.replace(/(.)/g, '$1$1').toUpperCase()}`;
  }
  if (HEX_6_RE.test(trimmed)) {
    return `#${trimmed.toUpperCase()}`;
  }
  return null;
}

export function resolveAccentSeed(presetId: string, customAccentHex?: string | null): string {
  if (presetId === 'custom') {
    const normalized = normalizeHexColor(customAccentHex);
    if (normalized) return normalized;
  }
  return (ACCENT_PRESETS.find((p) => p.id === presetId) ?? ACCENT_PRESETS[0]).seed;
}

function parseHex(hex: string): [number, number, number] {
  const clean = hex.replace('#', '').trim();
  const num = Number.parseInt(clean.length === 3 ? clean.replace(/(.)/g, '$1$1') : clean, 16);
  if (Number.isNaN(num)) return [37, 99, 235];
  return [(num >> 16) & 0xff, (num >> 8) & 0xff, num & 0xff];
}

function srgbToLinear(c: number): number {
  const v = c / 255;
  return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
}

export function relativeLuminance(hex: string): number {
  const [r, g, b] = parseHex(hex);
  return 0.2126 * srgbToLinear(r) + 0.7152 * srgbToLinear(g) + 0.0722 * srgbToLinear(b);
}

export function contrastRatio(hexA: string, hexB: string): number {
  const l1 = relativeLuminance(hexA);
  const l2 = relativeLuminance(hexB);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

export function computeThemeTokens(
  presetId: string,
  dark: boolean,
  options?: ThemePaletteOptions,
): ThemeTokens {
  const seed = Hct.fromInt(argbFromHex(resolveAccentSeed(presetId, options?.customAccentHex)));
  const scheme = new SchemeTonalSpot(seed, dark, 0);
  const tokens = Object.fromEntries(ROLES.map((role) => [role, hexFromArgb(scheme[role])])) as ThemeTokens;
  if (seed.chroma > 40) {
    const accent = (tone: number) => hexFromArgb(Hct.from(seed.hue, Math.min(seed.chroma, dark ? 60 : 84), tone).toInt());
    tokens.primary = accent(dark ? 78 : 42);
    tokens.onPrimary = accent(dark ? 16 : 100);
  }
  if (dark && options?.pureBlack) {
    tokens.surface = '#000000';
    tokens.surfaceContainerLowest = '#000000';
    tokens.surfaceContainer = '#000000';
  }
  return tokens;
}

export function applyThemePalette(presetId: string, dark: boolean, options?: ThemePaletteOptions): void {
  const root = document.documentElement;
  root.dataset.theme = dark ? 'dark' : 'light';
  for (const [name, value] of Object.entries(computeThemeTokens(presetId, dark, options))) {
    root.style.setProperty(`--${name.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`, value);
  }
}
