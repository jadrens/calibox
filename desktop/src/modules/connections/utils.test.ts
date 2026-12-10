import { describe, expect, it } from 'bun:test';
import type { ConnectionItem, ConnectionsSnapshot } from '../../types/mihomo';
import {
  computeConnectionSpeeds,
  filterAndSortConnections,
  formatDuration,
  formatSpeed,
  type ByteSample,
  type ConnectionWithSpeed,
} from './utils';

function makeConn(overrides: Partial<ConnectionItem> = {}): ConnectionItem {
  return {
    id: 'c1',
    metadata: {
      network: 'tcp',
      type: 'HTTP',
      sourceIP: '127.0.0.1',
      destinationIP: '1.1.1.1',
      sourcePort: '50000',
      destinationPort: '443',
      host: 'api.github.com',
      process: 'curl',
    },
    upload: 1000,
    download: 2000,
    start: '2026-01-01T00:00:00.000Z',
    chains: ['HK-01', 'Proxy'],
    rule: 'DomainSuffix',
    rulePayload: 'github.com',
    ...overrides,
  };
}

describe('computeConnectionSpeeds', () => {
  it('computes per-connection and total speeds from previous samples', () => {
    const prev = new Map<string, ByteSample>([
      ['c1', { down: 1000, up: 500, ts: 1000 }],
    ]);
    const snap: ConnectionsSnapshot = {
      downloadTotal: 5000,
      uploadTotal: 2000,
      connections: [
        makeConn({ id: 'c1', download: 3000, upload: 1500 }),
        makeConn({ id: 'c2', download: 2000, upload: 500 }),
      ],
    };

    const res = computeConnectionSpeeds(snap, prev, 3000);
    expect(res.items[0].downSpeed).toBe(1000);
    expect(res.items[0].upSpeed).toBe(500);
    expect(res.items[0].totalSpeed).toBe(1500);
    expect(res.items[1].downSpeed).toBe(0);
    expect(res.totalDownSpeed).toBe(1000);
    expect(res.totalUpSpeed).toBe(500);
    expect(res.nextSamples.size).toBe(2);
  });
});

describe('filterAndSortConnections', () => {
  const items: ConnectionWithSpeed[] = [
    {
      ...makeConn({
        id: '1',
        download: 100,
        upload: 500,
        start: '2026-01-01T00:00:10Z',
        chains: ['HK-01', 'Proxy'],
      }),
      downSpeed: 10,
      upSpeed: 10,
      totalSpeed: 20,
    },
    {
      ...makeConn({
        id: '2',
        download: 900,
        upload: 100,
        start: '2026-01-01T00:00:30Z',
        metadata: {
          network: 'tcp',
          type: 'HTTPS',
          sourceIP: '127.0.0.1',
          destinationIP: '8.8.8.8',
          sourcePort: '50001',
          destinationPort: '443',
          host: 'google.com',
          process: 'chrome',
        },
        chains: ['US-01', 'Proxy'],
        rulePayload: 'google.com',
      }),
      downSpeed: 500,
      upSpeed: 200,
      totalSpeed: 700,
    },
  ];

  it('filters with AND-search across all whitespace-separated segments', () => {
    expect(filterAndSortConnections(items, 'github hk-01', 'time').map((c) => c.id)).toEqual(['1']);
    expect(filterAndSortConnections(items, 'github us-01', 'time')).toEqual([]);
    expect(filterAndSortConnections(items, 'proxy', 'time')).toHaveLength(2);
  });

  it('sorts by time, download, upload, and speed', () => {
    expect(filterAndSortConnections(items, '', 'time').map((c) => c.id)).toEqual(['2', '1']);
    expect(filterAndSortConnections(items, '', 'download').map((c) => c.id)).toEqual(['2', '1']);
    expect(filterAndSortConnections(items, '', 'upload').map((c) => c.id)).toEqual(['1', '2']);
    expect(filterAndSortConnections(items, '', 'speed').map((c) => c.id)).toEqual(['2', '1']);
  });
});

describe('formatSpeed and formatDuration', () => {
  it('formats speeds cleanly', () => {
    expect(formatSpeed(0)).toBe('0 B/s');
    expect(formatSpeed(-5)).toBe('0 B/s');
    expect(formatSpeed(Number.NaN)).toBe('0 B/s');
    expect(formatSpeed(512)).toBe('512 B/s');
    expect(formatSpeed(2048)).toBe('2.0 KB/s');
  });

  it('formats elapsed duration cleanly', () => {
    const start = '2026-01-01T00:00:00.000Z';
    const base = new Date(start).getTime();
    expect(formatDuration('invalid', base)).toBe('—');
    expect(formatDuration(start, base + 45_000)).toBe('45s');
    expect(formatDuration(start, base + 125_000)).toBe('2m 5s');
    expect(formatDuration(start, base + 3_720_000)).toBe('1h 2m');
  });
});
