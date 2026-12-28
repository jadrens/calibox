import type { HistoryPoint, HistoryResponse, HistoryStep } from '~/types/calibox';
const DAY_MS = 86_400_000;
export const STEP_MS: Record<HistoryStep, number> = {
  '5m': 300_000,
  '1h': 3_600_000,
  '1d': DAY_MS,
};

export const dateOf = (iso: string) => iso.slice(0, 10);
export const hourOf = (iso: string) => Number(iso.slice(11, 13));

export function offsetMs(iso: string): number {
  const m = /([+-])(\d\d):(\d\d)$/.exec(iso);
  if (!m) return 0;
  return (m[1] === '-' ? -1 : 1) * (Number(m[2]) * 60 + Number(m[3])) * 60_000;
}
export function coreTime(ms: number, offset: number): string {
  return new Date(ms + offset).toISOString().slice(0, 16);
}

export function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00Z`) + days * DAY_MS).toISOString().slice(0, 10);
}

export function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(to) - Date.parse(from)) / DAY_MS);
}

export function addMonths(month: string, count: number): string {
  const [y, m] = month.split('-').map(Number);
  return new Date(Date.UTC(y, m - 1 + count, 1)).toISOString().slice(0, 7);
}

export const lastDayOf = (month: string) => addDays(`${addMonths(month, 1)}-01`, -1);
export function calendarDays(month: string): string[] {
  const first = `${month}-01`;
  const lead = (new Date(`${first}T00:00:00Z`).getUTCDay() + 6) % 7;
  const start = addDays(first, -lead);
  const total = Math.ceil((lead + Number(lastDayOf(month).slice(8))) / 7) * 7;
  return Array.from({ length: total }, (_, i) => addDays(start, i));
}

export const totalOf = (p?: { upload: number; download: number }) =>
  p ? p.upload + p.download : 0;

const EMPTY = { upload: 0, download: 0, connections: 0 };
export function fillPoints(data: HistoryResponse, now: number): HistoryPoint[] {
  const out: HistoryPoint[] = [];
  if (data.step === '1d') {
    const known = new Map(data.points.map((p) => [dateOf(p.start), p]));
    const today = dateOf(coreTime(now, offsetMs(data.startedAt)));
    const first = data.first ? dateOf(data.first) : today;
    const from = dateOf(data.from) > first ? dateOf(data.from) : first;
    const last = dateOf(coreTime(Date.parse(data.to) - 1, offsetMs(data.to)));
    const end = last < today ? last : today;
    for (let day = from; day <= end; day = addDays(day, 1)) {
      out.push(known.get(day) ?? { ...EMPTY, start: `${day}T00:00:00` });
    }
    return out;
  }
  const known = new Map(data.points.map((p) => [Date.parse(p.start), p]));
  const from = Math.max(Date.parse(data.from), data.first ? Date.parse(data.first) : now);
  const end = Math.min(Date.parse(data.to), now);
  const offset = offsetMs(data.from);
  for (let ms = from; ms < end; ms += STEP_MS[data.step]) {
    out.push(known.get(ms) ?? { ...EMPTY, start: coreTime(ms, offset) });
  }
  return out;
}
export function heatLevel(value: number, max: number): number {
  if (value <= 0 || max <= 0) return 0;
  return Math.max(1, Math.ceil(Math.sqrt(value / max) * 5));
}

const NICE = [1, 2, 4, 6, 8, 12, 16, 24, 32, 48, 64, 100, 128, 200, 256, 400, 512, 800, 1024];

export function niceMax(max: number): number {
  if (max < 1024) return 1024;
  const base = 1024 ** Math.floor(Math.log(max) / Math.log(1024));
  return (NICE.find((n) => n * base >= max) ?? 1024) * base;
}

export function autoStep(days: number): HistoryStep {
  if (days <= 2) return '5m';
  return days <= 31 ? '1h' : '1d';
}

const dateFormatCache = new Map<string, Intl.DateTimeFormat>();

function getDateFormatter(key: string, lang: string, options: Intl.DateTimeFormatOptions): Intl.DateTimeFormat {
  let fmt = dateFormatCache.get(key);
  if (!fmt) {
    if (dateFormatCache.size >= 64) dateFormatCache.clear();
    fmt = new Intl.DateTimeFormat(lang, options);
    dateFormatCache.set(key, fmt);
  }
  return fmt;
}

export function formatDay(date: string, lang: string, weekday = false): string {
  return getDateFormatter(`day:${lang}:${weekday ? 1 : 0}`, lang, {
    month: 'short',
    day: 'numeric',
    weekday: weekday ? 'short' : undefined,
    timeZone: 'UTC',
  }).format(new Date(`${date}T00:00:00Z`));
}

export function formatWeekday(date: string, lang: string): string {
  return getDateFormatter(`wd:${lang}`, lang, {
    weekday: 'short',
    timeZone: 'UTC',
  }).format(new Date(`${date}T00:00:00Z`));
}

export function formatMonth(month: string, lang: string): string {
  return getDateFormatter(`ym:${lang}`, lang, {
    year: 'numeric',
    month: 'long',
    timeZone: 'UTC',
  }).format(new Date(`${month}-01T00:00:00Z`));
}

export function formatSlot(start: string, step: HistoryStep, lang: string): string {
  const day = formatDay(dateOf(start), lang, step === '1d');
  return step === '1d' ? day : `${day} ${start.slice(11, 16)}`;
}

export function maxPointsValue(points: HistoryPoint[], pick: (p: HistoryPoint) => number, floor = 0): number {
  let best = floor;
  for (let i = 0; i < points.length; i++) {
    const v = pick(points[i]);
    if (v > best) best = v;
  }
  return best;
}
