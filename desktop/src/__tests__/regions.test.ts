import { describe, expect, it } from 'bun:test';
import { regionOf, withoutFlag } from '~/utils/regions';

describe('regions', () => {
  it('finds the region in common node names', () => {
    const cases: Record<string, string> = {
      '香港 03 IEPL': 'hk',
      'US-01': 'us',
      '🇯🇵 Tokyo': 'jp',
      SG02: 'sg',
      'IPLC-HK-01': 'hk',
      'proxy-china': 'cn',
      '印度尼西亚 01': 'id',
      '印度 01': 'in',
      UK: 'gb',
      land_vl_twmv1: 'tw',
      trans_hy2_hkal1: 'hk',
      land_ss_deor2: 'de',
      'land_ss_jpzo1{vhk1r}': 'jp',
    };
    for (const [name, id] of Object.entries(cases)) expect([name, regionOf(name)]).toEqual([name, id]);
  });

  it('leaves other names alone', () => {
    for (const name of ['DIRECT', 'REJECT', '自动选择', 'Focus node', 'fallback', 'LOAD', 'default', 'user1', 'demo1', 'auto1', 'rule2', 'local_mixed', 'telegram', 'land_tr_x1']) {
      expect([name, regionOf(name)]).toEqual([name, null]);
    }
  });

  it('drops a leading flag but never the whole name', () => {
    expect(withoutFlag('🇭🇰 香港 01')).toBe('香港 01');
    expect(withoutFlag('🇭🇰')).toBe('🇭🇰');
  });

  it('knows the short names of relays', () => {
    expect(['vhk1u', 'vtw2r', 'vus1', 'land_ss_deor2'].map(regionOf)).toEqual(['hk', 'tw', 'us', 'de']);
    expect(['vhk', 'vusage1', 'xvhk1', 'vca12ab'].map(regionOf)).toEqual([null, null, null, null]);
  });
});
