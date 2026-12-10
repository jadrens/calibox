import { describe, expect, it } from 'bun:test';
import { geositeBrandKey, matchBrandKey, normalizeGeositePayload } from './BrandIcon';

describe('matchBrandKey', () => {
  it('enforces whole-word boundaries for =prefixed rules', () => {
    expect(matchBrandKey('GPT-4o')).toBe('openai');
    expect(matchBrandKey('my gpt node')).toBe('openai');
    expect(matchBrandKey('Egypt')).toBeNull();

    expect(matchBrandKey('AI Proxy')).toBe('ai');
    expect(matchBrandKey('node-ai-01')).toBe('ai');
    expect(matchBrandKey('Railway')).toBeNull();

    expect(matchBrandKey('Project X')).toBe('x');
    expect(matchBrandKey('X-Global')).toBe('x');
    expect(matchBrandKey('Proxy')).toBeNull();

    expect(matchBrandKey('CN-Direct')).toBe('flag_cn');
    expect(matchBrandKey('HK/CN')).toBe('flag_cn');
    expect(matchBrandKey('ScanNode')).toBeNull();

    expect(matchBrandKey('JP-01')).toBe('flag_jp');
    expect(matchBrandKey('TW-02')).toBe('flag_tw');
    expect(matchBrandKey('US-West')).toBe('flag_us');
  });

  it('matches substring rules case-insensitively', () => {
    expect(matchBrandKey('OpenAI API')).toBe('openai');
    expect(matchBrandKey('CHATGPT-Plus')).toBe('openai');
    expect(matchBrandKey('Netflix 4K')).toBe('netflix');
    expect(matchBrandKey('YouTube Premium')).toBe('youtube');
    expect(matchBrandKey('gItHuB Copilot')).toBe('microsoft');
    expect(matchBrandKey('GitHub Enterprise')).toBe('github');
    expect(matchBrandKey('DeepSeek-V3')).toBe('deepseek');
    expect(matchBrandKey('Claude-3.5')).toBe('claude');
    expect(matchBrandKey('谷歌专线')).toBe('google');
    expect(matchBrandKey('人工智能节点')).toBe('ai');
  });

  it('returns null for unrecognized names', () => {
    expect(matchBrandKey('')).toBeNull();
    expect(matchBrandKey('Relay-Alpha-01')).toBeNull();
    expect(matchBrandKey('Direct-Route')).toBeNull();
  });

  it('respects rule precedence and additional whole-word tokens', () => {
    // OpenAI and Copilot appear before generic =ai / github rules
    expect(matchBrandKey('OpenAI AI')).toBe('openai');
    expect(matchBrandKey('GitHub Copilot')).toBe('microsoft');

    expect(matchBrandKey('Block Ads')).toBe('ads');
    expect(matchBrandKey('Reads')).toBeNull();
    expect(matchBrandKey('GFW-List')).toBe('censor');
    expect(matchBrandKey('Cloudflare CDN')).toBe('download');
    expect(matchBrandKey('Local LLM')).toBe('ai');
    expect(matchBrandKey('Meta Llama')).toBe('meta');
    expect(matchBrandKey('Bing Search')).toBe('microsoft');
    expect(matchBrandKey('xAI Endpoint')).toBe('grok');
    expect(matchBrandKey('Global Proxy')).toBe('global');
    expect(matchBrandKey('Load Balance')).toBe('load');
    expect(matchBrandKey('China Direct')).toBe('flag_cn');
  });
});

describe('normalizeGeositePayload', () => {
  it('strips negation flags like !cn and @attr suffixes', () => {
    expect(normalizeGeositePayload('netflix!cn@ads')).toBe('netflix');
    expect(normalizeGeositePayload('geosite:openai!cn@cn')).toBe('geosite:openai');
    expect(normalizeGeositePayload('geolocation-!cn')).toBe('geolocation-');
    expect(normalizeGeositePayload('youtube@ads@cn')).toBe('youtube');
    expect(normalizeGeositePayload('google  @ads  ')).toBe('google  ');
  });
});

describe('geositeBrandKey', () => {
  it('maps geosite payloads after stripping negations and attribute suffixes', () => {
    expect(geositeBrandKey('geosite:netflix!cn@ads')).toBe('netflix');
    expect(geositeBrandKey('geosite:openai@cn')).toBe('openai');
    expect(geositeBrandKey('geosite:cn!ads')).toBe('flag_cn');
    expect(geositeBrandKey('  geosite:gpt@ads  ')).toBe('openai');
    expect(geositeBrandKey('geosite:twitter!cn')).toBe('x');
    expect(geositeBrandKey('geosite:unknown-site!cn@ads')).toBeNull();
  });
});
