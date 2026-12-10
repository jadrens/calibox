import type { LogLevel } from '../../types/mihomo';

export const MAX_LOG_ENTRIES = 1500;

export interface LogItem {
  id: number;
  type: LogLevel | string;
  payload: string;
  time: string;
  source: 'ws' | 'tail';
}

export function formatLogTime(raw?: string): string {
  if (!raw) {
    const d = new Date();
    return d.toTimeString().slice(0, 8);
  }
  const d = new Date(raw);
  if (!Number.isNaN(d.getTime())) {
    return d.toTimeString().slice(0, 8);
  }
  return raw;
}

export function parseLogTailLine(line: string, id: number): LogItem {
  // Handle Mihomo logfmt: time="2026-..." level=info msg="..."
  const levelMatch = line.match(/\blevel=(\w+)/);
  const msgMatch = line.match(/\bmsg="(.*)"$/);
  const timeMatch = line.match(/\btime="([^"]+)"/);

  if (levelMatch || msgMatch) {
    return {
      id,
      type: levelMatch?.[1]?.toLowerCase() ?? 'info',
      payload: msgMatch?.[1]?.replace(/\\"/g, '"') ?? line,
      time: timeMatch?.[1] ? formatLogTime(timeMatch[1]) : '--:--:--',
      source: 'tail',
    };
  }

  // Handle bracketed format: [INFO] ...
  const bracketMatch = line.match(/^\[(DEBUG|INFO|WARNING|WARN|ERROR|SILENT)\]\s*(.*)$/i);
  if (bracketMatch) {
    const rawLevel = bracketMatch[1].toLowerCase();
    return {
      id,
      type: rawLevel === 'warn' ? 'warning' : rawLevel,
      payload: bracketMatch[2],
      time: '--:--:--',
      source: 'tail',
    };
  }

  return {
    id,
    type: 'info',
    payload: line,
    time: '--:--:--',
    source: 'tail',
  };
}

export function appendLogBatch(
  existing: LogItem[],
  incoming: LogItem[],
  maxEntries = MAX_LOG_ENTRIES
): LogItem[] {
  return [...incoming, ...existing].slice(0, maxEntries);
}

export function mergeTailLogs(
  existing: LogItem[],
  tailLines: string[],
  nextId: () => number,
  maxEntries = MAX_LOG_ENTRIES
): LogItem[] {
  const wsItems = existing.filter((item) => item.source === 'ws');
  const existingTailItems = existing.filter((item) => item.source !== 'ws');
  const seen = new Set<string>(existing.map((item) => `${item.type}|${item.time}|${item.payload}`));

  const parsedTail = tailLines
    .filter((line) => line.trim().length > 0)
    .map((line) => parseLogTailLine(line, nextId()))
    .reverse();

  const newTailItems: LogItem[] = [];
  for (const item of parsedTail) {
    const key = `${item.type}|${item.time}|${item.payload}`;
    if (seen.has(key)) continue;
    seen.add(key);
    newTailItems.push(item);
  }

  return [...wsItems, ...newTailItems, ...existingTailItems].slice(0, maxEntries);
}

export function filterLogs(
  logs: LogItem[],
  query: string,
  levelFilter: LogLevel | 'all'
): LogItem[] {
  const trimmed = query.trim().toLowerCase();
  return logs.filter((item) => {
    if (levelFilter !== 'all' && item.type.toLowerCase() !== levelFilter) {
      return false;
    }
    if (!trimmed) return true;
    return (
      item.payload.toLowerCase().includes(trimmed) ||
      item.type.toLowerCase().includes(trimmed) ||
      item.time.toLowerCase().includes(trimmed)
    );
  });
}
