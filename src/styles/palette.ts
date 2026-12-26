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

export interface ThemeTokens {
  bg: string;
  surface: string;
  surface2: string;
  surface3: string;
  raised: string;
  border: string;
  hairline: string;
  switchOff: string;
  text: string;
  textMuted: string;
  accent: string;
  onAccent: string;
  accentSoft: string;
  onAccentSoft: string;
}

export const ACCENT_PRESETS: AccentPreset[] = [
  { id: 'calibox', nameEn: 'Blue', nameZh: '蓝', seed: '#2563EB' },
  { id: 'teal', nameEn: 'Teal', nameZh: '青', seed: '#0D9488' },
  { id: 'green', nameEn: 'Green', nameZh: '绿', seed: '#16A34A' },
  { id: 'violet', nameEn: 'Violet', nameZh: '紫', seed: '#7C3AED' },
  { id: 'rose', nameEn: 'Rose', nameZh: '红', seed: '#E11D48' },
  { id: 'orange', nameEn: 'Orange', nameZh: '橙', seed: '#D95D24' },
];

const LIGHT: Omit<ThemeTokens, 'accent' | 'onAccent' | 'accentSoft' | 'onAccentSoft'> = {
  bg: '#f4f5f7',
  surface: '#ffffff',
  surface2: '#eeeff2',
  surface3: '#dfe1e6',
  raised: '#ffffff',
  border: '#dcdee3',
  hairline: '#ebecef',
  switchOff: '#b4b8c0',
  text: '#17181c',
  textMuted: '#5c606a',
};

const DARK: typeof LIGHT = {
  bg: '#131417',
  surface: '#1a1b1f',
  surface2: '#26282d',
  surface3: '#353840',
  raised: '#2c2e34',
  border: '#33353c',
  hairline: '#27292e',
  switchOff: '#555963',
  text: '#ebecef',
  textMuted: '#a0a4ae',
};

const BLACK: typeof LIGHT = { ...DARK, bg: '#000000', surface: '#000000', surface2: '#1b1c20', raised: '#212328', hairline: '#1f2125' };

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

function linearToSrgb(v: number): number {
  const clamped = Math.max(0, Math.min(1, v));
  const s = clamped <= 0.0031308 ? clamped * 12.92 : 1.055 * Math.pow(clamped, 1 / 2.4) - 0.055;
  return Math.round(s * 255);
}

function rgbToLch(r: number, g: number, b: number): [number, number, number] {
  const rl = srgbToLinear(r);
  const gl = srgbToLinear(g);
  const bl = srgbToLinear(b);
  const x = (0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl) / 0.95047;
  const y = 0.2126729 * rl + 0.7151522 * gl + 0.072175 * bl;
  const z = (0.0193339 * rl + 0.119192 * gl + 0.9503041 * bl) / 1.08883;
  const f = (t: number) => (t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16 / 116);
  const fx = f(x);
  const fy = f(y);
  const fz = f(z);
  const l = 116 * fy - 16;
  const a = 500 * (fx - fy);
  const bb = 200 * (fy - fz);
  let h = (Math.atan2(bb, a) * 180) / Math.PI;
  if (h < 0) h += 360;
  return [l, Math.hypot(a, bb), h];
}

function labToLinearRgb(l: number, a: number, b: number): [number, number, number] | null {
  const fy = (l + 16) / 116;
  const fx = a / 500 + fy;
  const fz = fy - b / 200;
  const inv = (t: number) => (t * t * t > 0.008856 ? t * t * t : (t - 16 / 116) / 7.787);
  const x = 0.95047 * inv(fx);
  const y = inv(fy);
  const z = 1.08883 * inv(fz);
  const rl = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z;
  const gl = -0.969266 * x + 1.8760108 * y + 0.041556 * z;
  const bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z;
  if (rl < -0.0005 || rl > 1.0005 || gl < -0.0005 || gl > 1.0005 || bl < -0.0005 || bl > 1.0005) {
    return null;
  }
  return [rl, gl, bl];
}

function lchToHex(l: number, chroma: number, hueDeg: number): string {
  const rad = (hueDeg * Math.PI) / 180;
  let low = 0;
  let high = chroma;
  let best = labToLinearRgb(l, 0, 0) ?? [0, 0, 0];
  const direct = labToLinearRgb(l, chroma * Math.cos(rad), chroma * Math.sin(rad));
  if (direct) {
    best = direct;
  } else {
    for (let i = 0; i < 20; i++) {
      const mid = (low + high) / 2;
      const rgb = labToLinearRgb(l, mid * Math.cos(rad), mid * Math.sin(rad));
      if (rgb) {
        low = mid;
        best = rgb;
      } else {
        high = mid;
      }
    }
  }
  const toHex = (v: number) => linearToSrgb(v).toString(16).padStart(2, '0');
  return `#${toHex(best[0])}${toHex(best[1])}${toHex(best[2])}`;
}

export function computeThemeTokens(
  presetId: string,
  dark: boolean,
  options?: ThemePaletteOptions,
): ThemeTokens {
  const [r, g, b] = parseHex(resolveAccentSeed(presetId, options?.customAccentHex));
  const [, c, hue] = rgbToLch(r, g, b);
  const softHue = hue > 265 && hue < 305 ? hue - 20 : hue;
  const base = !dark ? LIGHT : options?.pureBlack ? BLACK : DARK;
  return {
    ...base,
    accent: dark ? lchToHex(70, Math.min(c, 52), softHue) : lchToHex(46, Math.min(c, 78), hue),
    onAccent: dark ? '#0d0e11' : '#ffffff',
    accentSoft: dark ? lchToHex(25, Math.min(c, 22), softHue) : lchToHex(93.5, Math.min(c, 11), softHue),
    onAccentSoft: dark ? lchToHex(88, Math.min(c, 16), softHue) : lchToHex(30, Math.min(c, 48), hue),
  };
}

export function applyThemePalette(presetId: string, dark: boolean, options?: ThemePaletteOptions): void {
  const root = document.documentElement;
  root.dataset.theme = dark ? 'dark' : 'light';
  for (const [name, value] of Object.entries(computeThemeTokens(presetId, dark, options))) {
    root.style.setProperty(`--${name.replace(/[A-Z]|\d/g, (ch) => `-${ch.toLowerCase()}`)}`, value);
  }
}
