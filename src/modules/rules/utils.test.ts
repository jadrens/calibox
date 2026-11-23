import { describe, expect, it } from 'bun:test';
import type { MihomoRule, RuleProvider } from '~/types/mihomo';
import {
  collectRuleTypes,
  filterRules,
  formatDnsRecordType,
  indexRules,
  parseLinesList,
  parseRuleProviders,
} from './utils';

const SAMPLE_RULES: MihomoRule[] = [
  { type: 'DOMAIN-SUFFIX', payload: 'github.com', proxy: 'Proxy' },
  { type: 'DOMAIN-SUFFIX', payload: 'google.com', proxy: 'US-01' },
  { type: 'IP-CIDR', payload: '192.168.0.0/16', proxy: 'DIRECT' },
  { type: 'DOMAIN-KEYWORD', payload: 'anthropic', proxy: 'Proxy' },
  { type: 'MATCH', payload: '', proxy: 'Final' },
];

describe('indexRules', () => {
  it('attaches zero-based original indices without mutating inputs', () => {
    const indexed = indexRules(SAMPLE_RULES);
    expect(indexed).toHaveLength(SAMPLE_RULES.length);
    expect(indexed.map((r) => r.index)).toEqual([0, 1, 2, 3, 4]);
    expect(indexed[0]).toEqual({ ...SAMPLE_RULES[0], index: 0 });
    expect('index' in SAMPLE_RULES[0]).toBe(false);
  });
});

describe('filterRules', () => {
  const indexed = indexRules(SAMPLE_RULES);

  it('returns all rules when query is empty and typeFilter is unset or ALL', () => {
    expect(filterRules(indexed, '')).toHaveLength(5);
    expect(filterRules(indexed, '   ', 'ALL')).toHaveLength(5);
    expect(filterRules(indexed, '', 'all')).toHaveLength(5);
  });

  it('filters by rule type case-insensitively', () => {
    const suffix = filterRules(indexed, '', 'domain-suffix');
    expect(suffix.map((r) => r.index)).toEqual([0, 1]);

    const cidr = filterRules(indexed, '', 'IP-CIDR');
    expect(cidr.map((r) => r.index)).toEqual([2]);
  });

  it('performs whitespace-tokenized AND-search across type, payload, and proxy', () => {
    expect(filterRules(indexed, 'github proxy').map((r) => r.index)).toEqual([0]);
    expect(filterRules(indexed, 'domain-suffix us-01').map((r) => r.index)).toEqual([1]);
    expect(filterRules(indexed, 'github direct')).toEqual([]);
    expect(filterRules(indexed, 'proxy', 'DOMAIN-KEYWORD').map((r) => r.index)).toEqual([3]);
  });
});

describe('collectRuleTypes', () => {
  it('sorts rule types by frequency descending then alphabetically', () => {
    const rules: MihomoRule[] = [
      { type: 'MATCH', payload: '', proxy: 'Final' },
      { type: 'IP-CIDR', payload: '10.0.0.0/8', proxy: 'DIRECT' },
      { type: 'DOMAIN-SUFFIX', payload: 'a.com', proxy: 'Proxy' },
      { type: 'DOMAIN-SUFFIX', payload: 'b.com', proxy: 'Proxy' },
      { type: 'DOMAIN-KEYWORD', payload: 'test', proxy: 'Proxy' },
    ];
    expect(collectRuleTypes(rules)).toEqual([
      'DOMAIN-SUFFIX',
      'DOMAIN-KEYWORD',
      'IP-CIDR',
      'MATCH',
    ]);
  });
});

describe('parseRuleProviders', () => {
  it('handles nullish input and sorts providers by name', () => {
    expect(parseRuleProviders(undefined)).toEqual([]);
    expect(parseRuleProviders(null)).toEqual([]);

    const providers: Record<string, RuleProvider> = {
      zeta: {
        name: 'zeta',
        type: 'Rule',
        behavior: 'classical',
        vehicleType: 'HTTP',
        ruleCount: 10,
      },
      alpha: {
        name: 'alpha',
        type: 'Rule',
        behavior: 'domain',
        vehicleType: 'File',
        ruleCount: 20,
      },
    };
    expect(parseRuleProviders(providers).map((p) => p.name)).toEqual(['alpha', 'zeta']);
  });
});

describe('formatDnsRecordType', () => {
  it('formats standard DNS record type numbers and falls back to TYPE<code>', () => {
    expect(formatDnsRecordType(1)).toBe('A');
    expect(formatDnsRecordType(2)).toBe('NS');
    expect(formatDnsRecordType(5)).toBe('CNAME');
    expect(formatDnsRecordType(15)).toBe('MX');
    expect(formatDnsRecordType(16)).toBe('TXT');
    expect(formatDnsRecordType(28)).toBe('AAAA');
    expect(formatDnsRecordType(33)).toBe('SRV');
    expect(formatDnsRecordType(65)).toBe('HTTPS');
    expect(formatDnsRecordType(99)).toBe('TYPE99');
  });
});

describe('parseLinesList', () => {
  it('splits CRLF/LF lines, trims whitespace, and drops empty and # comment lines', () => {
    const raw = `
      # Top comment
      DOMAIN-SUFFIX,example.com,Proxy

      # Another comment
        IP-CIDR,192.168.1.0/24,DIRECT  \r
      \r
      MATCH,Proxy
    `;
    expect(parseLinesList(raw)).toEqual([
      'DOMAIN-SUFFIX,example.com,Proxy',
      'IP-CIDR,192.168.1.0/24,DIRECT',
      'MATCH,Proxy',
    ]);
  });
});
