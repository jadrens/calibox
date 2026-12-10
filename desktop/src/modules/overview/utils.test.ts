import { describe, expect, it } from 'bun:test';
import { formatBytes, formatRate, formatUptime, maskIpAddress, splitRateParts } from './utils';

describe('overview utils', () => {
  it('formats bytes consistently including 0 B and invalid/negative sentinel', () => {
    expect(formatBytes(0)).toBe('0 B');
    expect(formatBytes(-1)).toBe('—');
    expect(formatBytes(Number.NaN)).toBe('—');
    expect(formatBytes(Number.POSITIVE_INFINITY)).toBe('—');
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(1024)).toBe('1.00 KB');
    expect(formatBytes(15 * 1024 * 1024)).toBe('15.0 MB');
    expect(formatBytes(200 * 1024 * 1024 * 1024)).toBe('200 GB');
  });

  it('formats rates cleanly', () => {
    expect(formatRate(0)).toBe('0 B/s');
    expect(formatRate(-10)).toBe('—');
    expect(formatRate(Number.NaN)).toBe('—');
    expect(formatRate(2048)).toBe('2.00 KB/s');
  });

  it('splits rate into numeric value and unit parts', () => {
    expect(splitRateParts(-1)).toEqual({ value: '—', unit: '' });
    expect(splitRateParts(Number.NaN)).toEqual({ value: '—', unit: '' });
    expect(splitRateParts(0)).toEqual({ value: '0', unit: 'B/s' });
    expect(splitRateParts(640)).toEqual({ value: '640', unit: 'B/s' });
    expect(splitRateParts(1.5 * 1024 * 1024)).toEqual({ value: '1.50', unit: 'MB/s' });
    expect(splitRateParts(25.6 * 1024)).toEqual({ value: '25.6', unit: 'KB/s' });
  });

  it('formats uptime across hours and multi-day spans', () => {
    const start = '2026-11-24T00:00:00.000Z';
    const startMs = Date.parse(start);
    expect(formatUptime(null, startMs)).toBeNull();
    expect(formatUptime('invalid-date', startMs)).toBeNull();
    expect(formatUptime(start, startMs - 1000)).toBeNull();
    expect(formatUptime(start, startMs + 3661_000)).toBe('01:01:01');
    expect(formatUptime(start, startMs + (2 * 86400 + 3600 + 125) * 1000)).toBe('2d 01:02:05');
  });

  it('masks IPv4 and IPv6 addresses while keeping trailing identifier', () => {
    expect(maskIpAddress('203.0.113.42')).toBe('•••.•••.•••.42');
    expect(maskIpAddress('2001:db8::1')).toBe('••••:••••::1');
    expect(maskIpAddress('')).toBe('••••••');
  });
});
