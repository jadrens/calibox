import type { MihomoRule, RuleProvider } from '~/types/mihomo';

export interface IndexedRule extends MihomoRule {
  index: number;
}

const DNS_RECORD_TYPES: Record<number, string> = {
  1: 'A',
  2: 'NS',
  5: 'CNAME',
  15: 'MX',
  16: 'TXT',
  28: 'AAAA',
  33: 'SRV',
  65: 'HTTPS',
};

export function indexRules(rules: readonly MihomoRule[]): IndexedRule[] {
  return rules.map((rule, index) => ({ ...rule, index }));
}

export function filterRules(
  rules: readonly IndexedRule[],
  query: string,
  typeFilter?: string
): IndexedRule[] {
  const normalizedType = typeFilter?.trim().toLowerCase() ?? '';
  const filterByType = normalizedType.length > 0 && normalizedType !== 'all';
  const trimmedQuery = query.trim().toLowerCase();
  const segments = trimmedQuery ? trimmedQuery.split(/\s+/).filter(Boolean) : [];

  if (!filterByType && segments.length === 0) {
    return [...rules];
  }

  return rules.filter((rule) => {
    if (filterByType && rule.type.toLowerCase() !== normalizedType) {
      return false;
    }
    if (segments.length === 0) {
      return true;
    }
    const haystack = [rule.type, rule.payload, rule.proxy].filter(Boolean).join(' ').toLowerCase();
    return segments.every((seg) => haystack.includes(seg));
  });
}

export function collectRuleTypes(rules: readonly MihomoRule[]): string[] {
  const counts = new Map<string, number>();
  for (const rule of rules) {
    if (!rule.type) continue;
    counts.set(rule.type, (counts.get(rule.type) ?? 0) + 1);
  }
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([type]) => type);
}

export function parseRuleProviders(
  providers: Record<string, RuleProvider> | undefined | null
): RuleProvider[] {
  if (!providers) return [];
  return Object.values(providers).sort((a, b) => a.name.localeCompare(b.name));
}

export function formatDnsRecordType(typeCode: number): string {
  return DNS_RECORD_TYPES[typeCode] ?? `TYPE${typeCode}`;
}

export function parseLinesList(text: string): string[] {
  return text
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line.length > 0 && !line.startsWith('#'));
}
