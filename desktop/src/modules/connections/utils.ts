import type { ConnectionItem, ConnectionsSnapshot } from '../../types/mihomo';

export type ConnectionSortKey = 'time' | 'download' | 'upload' | 'speed';

export interface ConnectionWithSpeed extends ConnectionItem {
  downSpeed: number;
  upSpeed: number;
  totalSpeed: number;
}

export interface ByteSample {
  down: number;
  up: number;
  ts: number;
}

export function computeConnectionSpeeds(
  snapshot: ConnectionsSnapshot,
  prevSamples: Map<string, ByteSample>,
  nowMs: number
): {
  items: ConnectionWithSpeed[];
  nextSamples: Map<string, ByteSample>;
  totalDownSpeed: number;
  totalUpSpeed: number;
} {
  const nextSamples = new Map<string, ByteSample>();
  let totalDownSpeed = 0;
  let totalUpSpeed = 0;

  const items: ConnectionWithSpeed[] = (snapshot.connections ?? []).map((conn) => {
    const prev = prevSamples.get(conn.id);
    let downSpeed = 0;
    let upSpeed = 0;

    if (prev) {
      const dtSec = (nowMs - prev.ts) / 1000;
      if (dtSec > 0.1) {
        downSpeed = Math.max(0, (conn.download - prev.down) / dtSec);
        upSpeed = Math.max(0, (conn.upload - prev.up) / dtSec);
      }
    }

    nextSamples.set(conn.id, {
      down: conn.download,
      up: conn.upload,
      ts: nowMs,
    });

    totalDownSpeed += downSpeed;
    totalUpSpeed += upSpeed;

    return {
      ...conn,
      downSpeed,
      upSpeed,
      totalSpeed: downSpeed + upSpeed,
    };
  });

  return { items, nextSamples, totalDownSpeed, totalUpSpeed };
}

export function filterAndSortConnections(
  items: ConnectionWithSpeed[],
  query: string,
  sortBy: ConnectionSortKey
): ConnectionWithSpeed[] {
  const trimmed = query.trim().toLowerCase();
  const segments = trimmed ? trimmed.split(/\s+/).filter(Boolean) : [];

  const filtered = segments.length
    ? items.filter((conn) => {
        const m = conn.metadata;
        const haystack = [
          m.host,
          m.sniffHost,
          m.sourceIP,
          m.destinationIP,
          m.process,
          m.processPath,
          conn.rule,
          conn.rulePayload,
          conn.chains.join(' '),
        ]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        return segments.every((seg) => haystack.includes(seg));
      })
    : items;

  const sorted = [...filtered];
  sorted.sort((a, b) => {
    switch (sortBy) {
      case 'download':
        return b.download - a.download;
      case 'upload':
        return b.upload - a.upload;
      case 'speed':
        return b.totalSpeed - a.totalSpeed;
      case 'time':
      default:
        return new Date(b.start).getTime() - new Date(a.start).getTime();
    }
  });
  return sorted;
}

export function formatSpeed(bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) return '0 B/s';
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s'];
  const idx = Math.min(Math.floor(Math.log(bytesPerSec) / Math.log(1024)), units.length - 1);
  const val = bytesPerSec / Math.pow(1024, idx);
  return `${val >= 100 || idx === 0 ? val.toFixed(0) : val.toFixed(1)} ${units[idx]}`;
}

export function formatDuration(startIso: string, nowMs: number): string {
  const startMs = new Date(startIso).getTime();
  if (Number.isNaN(startMs)) return '—';
  const sec = Math.max(0, Math.floor((nowMs - startMs) / 1000));
  if (sec < 60) return `${sec}s`;
  const min = Math.floor(sec / 60);
  if (min < 60) return `${min}m ${sec % 60}s`;
  const hr = Math.floor(min / 60);
  return `${hr}h ${min % 60}m`;
}
