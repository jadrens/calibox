import { describe, expect, it } from 'bun:test';
import {
  appendLogBatch,
  filterLogs,
  mergeTailLogs,
  parseLogTailLine,
  type LogItem,
} from './utils';

describe('parseLogTailLine', () => {
  it('parses logfmt lines with level, msg, and time', () => {
    const item = parseLogTailLine(
      'time="2026-01-01T12:34:56Z" level=warning msg="dial \\"proxy\\" failed"',
      7
    );
    expect(item.id).toBe(7);
    expect(item.type).toBe('warning');
    expect(item.payload).toBe('dial "proxy" failed');
    expect(item.source).toBe('tail');
    expect(item.time).toMatch(/^\d{2}:\d{2}:\d{2}$/);
  });

  it('parses bracketed log levels and falls back to plain info line with deterministic time', () => {
    const warn = parseLogTailLine('[WARN] connection reset', 1);
    expect(warn.type).toBe('warning');
    expect(warn.payload).toBe('connection reset');
    expect(warn.time).toBe('--:--:--');

    const plain = parseLogTailLine('plain startup message', 2);
    expect(plain.type).toBe('info');
    expect(plain.payload).toBe('plain startup message');
    expect(plain.time).toBe('--:--:--');

    const noTimeLogfmt = parseLogTailLine('level=error msg="missing timestamp"', 3);
    expect(noTimeLogfmt.type).toBe('error');
    expect(noTimeLogfmt.payload).toBe('missing timestamp');
    expect(noTimeLogfmt.time).toBe('--:--:--');
  });
});

describe('appendLogBatch', () => {
  it('prepends incoming newest-first batch onto existing and caps at maxEntries', () => {
    const existing: LogItem[] = [
      { id: 1, type: 'info', payload: 'old1', time: '00:00:01', source: 'ws' },
      { id: 2, type: 'info', payload: 'old2', time: '00:00:02', source: 'ws' },
    ];
    const incoming: LogItem[] = [
      { id: 4, type: 'info', payload: 'new2', time: '00:00:04', source: 'ws' },
      { id: 3, type: 'info', payload: 'new1', time: '00:00:03', source: 'ws' },
    ];

    const merged = appendLogBatch(existing, incoming, 3);
    expect(merged.map((i) => i.payload)).toEqual(['new2', 'new1', 'old1']);
  });
});

describe('mergeTailLogs', () => {
  it('deduplicates against existing items, keeps ws above tail, and respects maxEntries', () => {
    let seq = 10;
    const nextId = () => seq++;

    const sampleTime = parseLogTailLine(
      'time="2026-01-01T10:00:00Z" level=info msg="existing line"',
      0
    ).time;

    const existing: LogItem[] = [
      { id: 1, type: 'error', payload: 'live ws error', time: '10:05:00', source: 'ws' },
      { id: 2, type: 'info', payload: 'existing line', time: sampleTime, source: 'tail' },
    ];

    const tailLines = [
      'time="2026-01-01T10:00:00Z" level=info msg="existing line"',
      'time="2026-01-01T10:01:00Z" level=debug msg="tail one"',
      'time="2026-01-01T10:02:00Z" level=info msg="tail two"',
      'time="2026-01-01T10:02:00Z" level=info msg="tail two"',
    ];

    const merged = mergeTailLogs(existing, tailLines, nextId, 10);
    expect(merged.map((i) => `${i.source}:${i.payload}`)).toEqual([
      'ws:live ws error',
      'tail:tail two',
      'tail:tail one',
      'tail:existing line',
    ]);

    const capped = mergeTailLogs(existing, tailLines, nextId, 2);
    expect(capped).toHaveLength(2);
    expect(capped[0].source).toBe('ws');
  });

  it('produces zero duplicates across repeated mergeTailLogs calls on plain non-logfmt lines', () => {
    let seq = 1;
    const nextId = () => seq++;

    const plainLines = [
      'starting mihomo core',
      '[WARN] listening on 127.0.0.1:7890',
      'level=info msg="config loaded without timestamp"',
    ];

    const first = mergeTailLogs([], plainLines, nextId, 50);
    expect(first).toHaveLength(3);
    expect(first.every((item) => item.time === '--:--:--')).toBe(true);

    const second = mergeTailLogs(first, plainLines, nextId, 50);
    const third = mergeTailLogs(second, plainLines, nextId, 50);
    expect(second).toHaveLength(3);
    expect(third).toHaveLength(3);
    expect(third.map((item) => item.payload)).toEqual(first.map((item) => item.payload));
  });
});

describe('filterLogs', () => {
  const logs: LogItem[] = [
    { id: 1, type: 'info', payload: 'connected to HK-01', time: '12:00:00', source: 'ws' },
    { id: 2, type: 'error', payload: 'DNS timeout', time: '12:00:01', source: 'tail' },
  ];

  it('filters by level and query substring', () => {
    expect(filterLogs(logs, '', 'all')).toHaveLength(2);
    expect(filterLogs(logs, '', 'error').map((l) => l.id)).toEqual([2]);
    expect(filterLogs(logs, 'hk-01', 'all').map((l) => l.id)).toEqual([1]);
    expect(filterLogs(logs, '12:00:01', 'error').map((l) => l.id)).toEqual([2]);
  });
});
