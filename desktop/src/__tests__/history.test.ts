import { describe, expect, it } from 'bun:test';
import type { HistoryResponse } from '~/types/calibox';
import {
  autoStep,
  calendarDays,
  coreTime,
  fillPoints,
  formatMonth,
  formatWeekday,
  heatLevel,
  lastDayOf,
  maxPointsValue,
  niceMax,
  offsetMs,
  totalOf,
} from '~/utils/history';

const base: HistoryResponse = {
  enabled: true,
  persist: true,
  step: '1h',
  from: '2026-12-26T00:00:00+08:00',
  to: '2026-12-27T00:00:00+08:00',
  first: '2026-12-26T01:00:00+08:00',
  startedAt: '2026-12-26T01:10:00+08:00',
  upload: 1,
  download: 2,
  connections: 1,
  points: [{ start: '2026-12-26T02:00:00+08:00', upload: 1, download: 2, connections: 1 }],
};

describe('traffic history', () => {
  it('uses the time zone of the core', () => {
    expect(offsetMs('2026-01-01T00:00:00-03:30')).toBe(-12_600_000);
    expect(coreTime(Date.parse('2026-12-25T17:00:00Z'), offsetMs(base.from))).toBe('2026-12-26T01:00');
  });
  it('fills periods without traffic from the first record until now', () => {
    const filled = fillPoints(base, Date.parse('2026-12-26T04:30:00+08:00'));
    expect(filled.map((p) => p.start.slice(11, 13))).toEqual(['01', '02', '03', '04']);
    expect(filled.map((p) => p.download)).toEqual([0, 2, 0, 0]);
  });
  it('lays out whole weeks from Monday', () => {
    const days = calendarDays('2026-12');
    expect([days[0], days.length % 7]).toEqual(['2026-11-30', 0]);
    expect(lastDayOf('2028-02')).toBe('2028-02-29');
  });
  it('picks steps, axis ends and heat levels', () => {
    expect([autoStep(1), autoStep(7), autoStep(90)]).toEqual(['5m', '1h', '1d']);
    expect([niceMax(0), niceMax(3 * 1024 ** 3)]).toEqual([1024, 4 * 1024 ** 3]);
    expect([heatLevel(0, 10), heatLevel(1, 1000), heatLevel(1000, 1000)]).toEqual([0, 1, 5]);
  });
  it('caches date formatters and scans large point arrays without spread stack limits', () => {
    expect(formatWeekday('2026-12-28', 'en')).toBe(formatWeekday('2026-12-21', 'en'));
    expect(formatMonth('2026-12', 'en')).toContain('2026');
    const large = Array.from({ length: 10_000 }, (_, i) => ({
      start: '2026-12-26T00:00',
      upload: i,
      download: i * 2,
      connections: 1,
    }));
    expect(maxPointsValue(large, totalOf)).toBe(9999 * 3);
    expect(maxPointsValue([], totalOf, 1)).toBe(1);
  });
});
