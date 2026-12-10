export interface RateParts {
  value: string;
  unit: string;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '—';
  if (bytes === 0) return '0 B';
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let value = bytes / 1024;
  let idx = 0;
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024;
    idx++;
  }
  return `${value >= 100 ? value.toFixed(0) : value >= 10 ? value.toFixed(1) : value.toFixed(2)} ${units[idx]}`;
}

export function formatRate(bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec < 0) return '—';
  return `${formatBytes(bytesPerSec)}/s`;
}

export function splitRateParts(bytesPerSec: number): RateParts {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec < 0) {
    return { value: '—', unit: '' };
  }
  if (bytesPerSec === 0) {
    return { value: '0', unit: 'B/s' };
  }
  if (bytesPerSec < 1024) {
    return { value: String(Math.round(bytesPerSec)), unit: 'B/s' };
  }
  const units = ['KB', 'MB', 'GB', 'TB'];
  let value = bytesPerSec / 1024;
  let idx = 0;
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024;
    idx++;
  }
  const formatted = value >= 100 ? value.toFixed(0) : value >= 10 ? value.toFixed(1) : value.toFixed(2);
  return { value: formatted, unit: `${units[idx]}/s` };
}

export function formatUptime(
  startedAt: string | null | undefined,
  nowMs: number = Date.now()
): string | null {
  if (!startedAt) return null;
  const startedMs = Date.parse(startedAt);
  if (Number.isNaN(startedMs) || nowMs < startedMs) return null;
  const totalSeconds = Math.floor((nowMs - startedMs) / 1000);
  const days = Math.floor(totalSeconds / 86400);
  const hours = Math.floor((totalSeconds % 86400) / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;
  const hms = [hours, minutes, seconds].map((n) => String(n).padStart(2, '0')).join(':');
  return days > 0 ? `${days}d ${hms}` : hms;
}

export function maskIpAddress(ip: string): string {
  const trimmed = ip.trim();
  if (!trimmed) return '••••••';
  if (trimmed.includes('.')) {
    const parts = trimmed.split('.');
    if (parts.length === 4) {
      return `•••.•••.•••.${parts[3]}`;
    }
  }
  if (trimmed.includes(':')) {
    const parts = trimmed.split(':');
    let lastNonEmpty = -1;
    for (let i = parts.length - 1; i >= 0; i--) {
      if (parts[i].length > 0) {
        lastNonEmpty = i;
        break;
      }
    }
    return parts
      .map((seg, idx) => (seg.length === 0 || idx === lastNonEmpty ? seg : '••••'))
      .join(':');
  }
  return '••••••';
}
