import { Layers } from 'lucide-react';
import { BRAND_SVG_ICONS } from './brandIconsData';

// Mirrors mihomo-android's Brands.java keyword matching; "=" prefix means whole word.
const BRAND_RULES: Array<[string, string]> = [
  ['openai', 'openai'],
  ['chatgpt', 'openai'],
  ['=gpt', 'openai'],
  ['anthropic', 'anthropic'],
  ['claude', 'claude'],
  ['gemini', 'gemini'],
  ['bard', 'gemini'],
  ['google', 'google'],
  ['谷歌', 'google'],
  ['=meta', 'meta'],
  ['llama', 'meta'],
  ['microsoft', 'microsoft'],
  ['微软', 'microsoft'],
  ['copilot', 'microsoft'],
  ['=bing', 'microsoft'],
  ['azure', 'microsoft'],
  ['apple', 'apple'],
  ['苹果', 'apple'],
  ['grok', 'grok'],
  ['=xai', 'grok'],
  ['deepseek', 'deepseek'],
  ['perplexity', 'perplexity'],
  ['mistral', 'mistral'],
  ['=ai', 'ai'],
  ['otherai', 'ai'],
  ['=genai', 'ai'],
  ['=aigc', 'ai'],
  ['=llm', 'ai'],
  ['人工智能', 'ai'],
  ['github', 'github'],
  ['telegram', 'telegram'],
  ['whatsapp', 'whatsapp'],
  ['=x', 'x'],
  ['twitter', 'x'],
  ['reddit', 'reddit'],
  ['discord', 'discord'],
  ['tiktok', 'tiktok'],
  ['pixiv', 'pixiv'],
  ['youtube', 'youtube'],
  ['netflix', 'netflix'],
  ['twitch', 'twitch'],
  ['bahamut', 'bahamut'],
  ['stream', 'stream'],
  ['social', 'social'],
  ['crypto', 'bitcoin'],
  ['=ads', 'ads'],
  ['censer', 'censor'],
  ['=gfw', 'censor'],
  ['download', 'download'],
  ['=cdn', 'download'],
  ['fallback', 'fallback'],
  ['=load', 'load'],
  ['=global', 'global'],
  ['=china', 'flag_cn'],
  ['=cn', 'flag_cn'],
  ['=tw', 'flag_tw'],
  ['=jp', 'flag_jp'],
  ['=us', 'flag_us'],
];

export function matchBrandKey(name: string): string | null {
  const lower = name.toLowerCase();
  const words = lower.split(/[^a-z0-9]+/).filter(Boolean);
  for (const [pattern, key] of BRAND_RULES) {
    const matched = pattern.startsWith('=')
      ? words.includes(pattern.slice(1))
      : lower.includes(pattern);
    if (matched) return key;
  }
  return null;
}

/**
 * Matches mihomo-android's Brands.geosite(payload): drops negations like `!cn` and `@attr`
 * suffixes before matching brand keywords.
 */
export function normalizeGeositePayload(payload: string): string {
  return payload.replace(/!\w+/g, '').replace(/@.*$/, '');
}

export function geositeBrandKey(payload: string): string | null {
  return matchBrandKey(normalizeGeositePayload(payload));
}

export function BrandIcon({
  name,
  size = 18,
  geosite = false,
}: {
  name: string;
  size?: number;
  geosite?: boolean;
}) {
  const key = geosite ? geositeBrandKey(name) : matchBrandKey(name);
  const def = key ? BRAND_SVG_ICONS[key] : undefined;

  if (!def) {
    return geosite ? null : <Layers size={size} />;
  }

  const width = def.isFlag ? Math.round(size * 1.35) : size;
  const height = def.isFlag ? Math.round(size * 0.9) : size;

  return (
    <svg
      width={width}
      height={height}
      viewBox={def.viewBox}
      fill="none"
      aria-hidden="true"
      style={
        def.isFlag
          ? { borderRadius: 3, overflow: 'hidden', flexShrink: 0, display: 'block' }
          : { flexShrink: 0, display: 'block' }
      }
    >
      {def.paths.map((p, idx) => (
        <path key={idx} d={p.d} fill={p.fill} fillRule={p.fillRule} />
      ))}
    </svg>
  );
}
