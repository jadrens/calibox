import { describe, expect, it } from 'bun:test';
import { regionOf } from '~/utils/regions';

describe('regions', () => {
  it('finds the region in common node names', () => {
    expect(regionOf('香港 03 IEPL')).toBe('hk');
    expect(regionOf('US-01')).toBe('us');
    expect(regionOf('🇯🇵 Tokyo')).toBe('jp');
    expect(regionOf('SG02')).toBe('sg');
  });

  it('leaves other names alone', () => {
    expect(regionOf('DIRECT')).toBeNull();
    expect(regionOf('自动选择')).toBeNull();
    expect(regionOf('Focus node')).toBeNull();
  });
});
