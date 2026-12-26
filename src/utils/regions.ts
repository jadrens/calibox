export interface Region {
  id: string;
  zh: string;
  en: string;
  match: RegExp;
}

export const REGIONS: Region[] = [
  { id: 'hk', zh: '香港', en: 'Hong Kong', match: /香港|🇭🇰|\bHK\d*\b|hong ?kong/i },
  { id: 'tw', zh: '台湾', en: 'Taiwan', match: /台湾|台灣|台北|🇹🇼|\bTW\d*\b|taiwan/i },
  { id: 'jp', zh: '日本', en: 'Japan', match: /日本|东京|大阪|🇯🇵|\bJP\d*\b|japan|tokyo|osaka/i },
  { id: 'sg', zh: '新加坡', en: 'Singapore', match: /新加坡|狮城|🇸🇬|\bSG\d*\b|singapore/i },
  { id: 'us', zh: '美国', en: 'United States', match: /美国|美國|洛杉矶|硅谷|西雅图|🇺🇸|\bUSA?\d*\b|united states|los angeles/i },
  { id: 'kr', zh: '韩国', en: 'Korea', match: /韩国|韓國|首尔|🇰🇷|\bKR\d*\b|korea|seoul/i },
  { id: 'gb', zh: '英国', en: 'United Kingdom', match: /英国|伦敦|🇬🇧|\b(UK|GB)\d*\b|united kingdom|london/i },
  { id: 'de', zh: '德国', en: 'Germany', match: /德国|法兰克福|🇩🇪|\bDE\d*\b|germany|frankfurt/i },
  { id: 'fr', zh: '法国', en: 'France', match: /法国|巴黎|🇫🇷|\bFR\d*\b|france|paris/i },
  { id: 'nl', zh: '荷兰', en: 'Netherlands', match: /荷兰|🇳🇱|\bNL\d*\b|netherlands|amsterdam/i },
  { id: 'ca', zh: '加拿大', en: 'Canada', match: /加拿大|🇨🇦|\bCA\d*\b|canada/i },
  { id: 'au', zh: '澳大利亚', en: 'Australia', match: /澳大利亚|澳洲|悉尼|🇦🇺|\bAU\d*\b|australia|sydney/i },
];

export function regionOf(name: string): string | null {
  return REGIONS.find((r) => r.match.test(name))?.id ?? null;
}
