type Row = [id: string, zh: string, en: string, chinese: string, words: string, codes: string];

const ROWS: Row[] = [
  ['hk', '香港', 'Hong Kong', '香港|深港|沪港|广港', 'hong ?kong', 'hk|hkg'],
  ['tw', '台湾', 'Taiwan', '台湾|台灣|臺灣|台北', 'taiwan|taipei', 'tw|twn'],
  ['mo', '澳门', 'Macao', '澳门|澳門', 'macau|macao', 'mo|mac'],
  ['cn', '中国', 'China', '中国|大陆|回国', 'china', 'cn|chn'],
  ['jp', '日本', 'Japan', '日本|东京|大阪|沪日', 'japan|tokyo|osaka', 'jp|jpn'],
  ['kr', '韩国', 'Korea', '韩国|韓國|首尔', 'korea|seoul', 'kr|kor'],
  ['sg', '新加坡', 'Singapore', '新加坡|狮城|獅城', 'singapore', 'sg|sgp'],
  ['us', '美国', 'United States', '美国|美國|洛杉矶|硅谷|西雅图|圣何塞', 'united states|america|los angeles|san jose|seattle', 'us|usa'],
  ['ca', '加拿大', 'Canada', '加拿大', 'canada|toronto', 'ca|can'],
  ['gb', '英国', 'United Kingdom', '英国|英國|伦敦', 'united kingdom|britain|london', 'uk|gb|gbr'],
  ['eu', '欧洲', 'Europe', '欧洲|歐洲|欧盟', 'europe', 'eu'],
  ['de', '德国', 'Germany', '德国|德國|法兰克福', 'germany|frankfurt', 'de|deu'],
  ['fr', '法国', 'France', '法国|法國|巴黎', 'france|paris', 'fr|fra'],
  ['nl', '荷兰', 'Netherlands', '荷兰|荷蘭|阿姆斯特丹', 'netherlands|amsterdam', 'nl|nld'],
  ['ru', '俄罗斯', 'Russia', '俄罗斯|俄羅斯|莫斯科', 'russia|moscow', 'ru|rus'],
  ['tr', '土耳其', 'Turkey', '土耳其|伊斯坦布尔', 'turkey|türkiye|istanbul', 'tur'],
  ['au', '澳大利亚', 'Australia', '澳大利亚|澳洲|悉尼', 'australia|sydney', 'au|aus'],
  ['nz', '新西兰', 'New Zealand', '新西兰', 'new zealand', 'nz|nzl'],
  ['id', '印度尼西亚', 'Indonesia', '印尼|印度尼西亚|雅加达', 'indonesia|jakarta', 'idn'],
  ['in', '印度', 'India', '印度(?!尼西亚)|孟买', 'india|mumbai', 'ind'],
  ['my', '马来西亚', 'Malaysia', '马来西亚|馬來西亞|吉隆坡', 'malaysia', 'mys'],
  ['th', '泰国', 'Thailand', '泰国|泰國|曼谷', 'thailand|bangkok', 'tha'],
  ['vn', '越南', 'Vietnam', '越南', 'vietnam', 'vn|vnm'],
  ['ph', '菲律宾', 'Philippines', '菲律宾|菲律賓', 'philippines', 'ph|phl'],
  ['it', '意大利', 'Italy', '意大利|米兰', 'italy|milan', 'ita'],
  ['es', '西班牙', 'Spain', '西班牙|马德里', 'spain|madrid', 'esp'],
  ['pt', '葡萄牙', 'Portugal', '葡萄牙', 'portugal', 'prt'],
  ['ch', '瑞士', 'Switzerland', '瑞士|苏黎世', 'switzerland|zurich', 'che'],
  ['at', '奥地利', 'Austria', '奥地利', 'austria|vienna', 'aut'],
  ['se', '瑞典', 'Sweden', '瑞典', 'sweden|stockholm', 'swe'],
  ['no', '挪威', 'Norway', '挪威', 'norway', 'nor'],
  ['fi', '芬兰', 'Finland', '芬兰', 'finland|helsinki', 'fin'],
  ['pl', '波兰', 'Poland', '波兰', 'poland|warsaw', 'pol'],
  ['ua', '乌克兰', 'Ukraine', '乌克兰', 'ukraine|kyiv', 'ukr'],
  ['ie', '爱尔兰', 'Ireland', '爱尔兰', 'ireland|dublin', 'irl'],
  ['ae', '阿联酋', 'UAE', '阿联酋|迪拜', 'uae|dubai', 'are'],
  ['il', '以色列', 'Israel', '以色列', 'israel', 'isr'],
  ['kz', '哈萨克斯坦', 'Kazakhstan', '哈萨克斯坦', 'kazakhstan', 'kaz'],
  ['za', '南非', 'South Africa', '南非', 'south africa', 'zaf'],
  ['mx', '墨西哥', 'Mexico', '墨西哥', 'mexico', 'mex'],
  ['br', '巴西', 'Brazil', '巴西|圣保罗', 'brazil|sao paulo', 'br|bra'],
  ['ar', '阿根廷', 'Argentina', '阿根廷', 'argentina', 'arg'],
];

export const REGIONS = ROWS.map(([id]) => id);
const LABELS = new Map<string, string>(ROWS.map(([id, zh, en]) => [id, `${zh} ${en}`]));
const displayNamesCache = new Map<string, Intl.DisplayNames>();

export function regionName(id: string, lang: string): string {
  let fmt = displayNamesCache.get(lang);
  if (!fmt) {
    if (displayNamesCache.size >= 32) displayNamesCache.clear();
    fmt = new Intl.DisplayNames(lang, { type: 'region', style: 'short' });
    displayNamesCache.set(lang, fmt);
  }
  return fmt.of(id.toUpperCase()) ?? id;
}

const COMPACT = /^(?:hk|tw|jp|kr|sg|us|ca|uk|gb|de|fr|nl|au|ru|tr|vn)$/;
const COMMON_WORDS = 'demo|desk|deep|dell|user|used|auto|free|from|cafe|call|card|case|cash|tree|true|trip|rule|ruby|gbps';
const flagEmoji = (id: string) => String.fromCodePoint(...[...id].map((c) => 0x1f1e6 + c.charCodeAt(0) - 97));

const MATCHERS = ROWS.map(([id, , , chinese, words, codes]): [string, RegExp] => {
  const compact = codes.split('|').filter((code) => COMPACT.test(code));
  const parts = [flagEmoji(id), chinese, `(?<![a-z])(?:${words})(?![a-z])`, `(?<![a-z0-9])(?:${codes})(?![a-z])`];
  if (compact.length > 0) parts.push(`(?<![a-z0-9])(?!${COMMON_WORDS})(?:${compact.join('|')})[a-z]{2}\\d+(?![a-z0-9])`, `(?<![a-z0-9])v(?:${compact.join('|')})\\d+[a-z]?(?![a-z0-9])`);
  return [id, new RegExp(parts.join('|'), 'iu')];
});

const cache = new Map<string, string | null>();

export function regionOf(name: string): string | null {
  const known = cache.get(name);
  if (known !== undefined) return known;
  let found: string | null = null;
  let first = Number.POSITIVE_INFINITY;
  for (const [id, re] of MATCHERS) {
    const at = name.search(re);
    if (at >= 0 && at < first) {
      first = at;
      found = id;
    }
  }
  if (cache.size >= 8192) cache.clear();
  cache.set(name, found);
  return found;
}

/** What a search for the region can match. */
export function regionLabel(name: string): string {
  const id = regionOf(name);
  return (id && LABELS.get(id)) || '';
}

export function withoutFlag(name: string): string {
  return name.replace(/^\p{Regional_Indicator}{2}\s*/u, '') || name;
}

export function startsWithEmoji(name: string): boolean {
  return /^(?:\p{Extended_Pictographic}|\p{Regional_Indicator})/u.test(name);
}
