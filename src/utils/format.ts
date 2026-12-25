export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let idx = 0;
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024;
    idx += 1;
  }
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(1)} ${units[idx]}`;
}

export function formatSpeedParts(bytesPerSec: number): { value: string; unit: string } {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) {
    return { value: '0', unit: 'B/s' };
  }
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s'];
  let v = bytesPerSec;
  let idx = 0;
  while (v >= 1024 && idx < units.length - 1) {
    v /= 1024;
    idx += 1;
  }
  return {
    value: v >= 100 || idx === 0 ? v.toFixed(0) : v.toFixed(1),
    unit: units[idx],
  };
}

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return '0s';
  const s = Math.floor(seconds);
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  if (d > 0) return `${d}d ${h}h`;
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m ${rem}s`;
  return `${rem}s`;
}

export function delayColor(delay: number | undefined | null): string {
  if (delay === undefined || delay === null) return 'var(--text-muted)';
  if (delay <= 0) return 'var(--danger)';
  if (delay < 200) return 'var(--success)';
  if (delay < 600) return 'var(--warning)';
  return 'var(--danger)';
}

export function formatTimestamp(isoOrEpoch: string | number | null | undefined): string {
  if (!isoOrEpoch) return '-';
  const date =
    typeof isoOrEpoch === 'number'
      ? new Date(isoOrEpoch > 1e12 ? isoOrEpoch : isoOrEpoch * 1000)
      : new Date(isoOrEpoch);
  if (Number.isNaN(date.getTime())) return String(isoOrEpoch);
  return date.toLocaleString();
}
