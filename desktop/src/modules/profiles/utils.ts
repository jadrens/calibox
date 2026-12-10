import type { ProfileProgressEvent, ProfileProgressStage } from '../../types/ipc';

export { formatBytes } from '../overview/utils';

export function formatTimestamp(iso: string, lang: string): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  try {
    return new Intl.DateTimeFormat(lang === 'zh' ? 'zh-CN' : 'en-US', {
      month: 'short',
      day: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    }).format(date);
  } catch {
    return date.toLocaleString();
  }
}

export function parseHeadersText(text: string): Record<string, string> {
  const result: Record<string, string> = {};
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line) continue;
    const colonIdx = line.indexOf(':');
    if (colonIdx <= 0) continue;
    const key = line.slice(0, colonIdx).trim();
    const val = line.slice(colonIdx + 1).trim();
    if (key) {
      result[key] = val;
    }
  }
  return result;
}

export function formatHeadersText(headers: Record<string, string>): string {
  const entries = Object.entries(headers);
  if (entries.length === 0) return 'User-Agent: clash.meta';
  return entries.map(([k, v]) => `${k}: ${v}`).join('\n');
}

export function getProgressPercent(event: ProfileProgressEvent): number {
  if (event.stage === 'done') return 100;
  if (event.stage === 'error') return 100;
  if (event.stage === 'downloading' && event.totalBytes && event.totalBytes > 0) {
    return Math.min(95, Math.max(10, Math.round((event.downloadedBytes / event.totalBytes) * 80)));
  }
  const map: Record<ProfileProgressStage, number> = {
    connecting: 12,
    downloading: 45,
    validating: 75,
    compiling: 88,
    reloading: 95,
    done: 100,
    error: 100,
  };
  return map[event.stage] ?? 0;
}

export function basenameWithoutExt(filePath: string): string {
  const normalized = filePath.replace(/\\/g, '/');
  const file = normalized.split('/').pop() ?? 'profile';
  return file.replace(/\.(ya?ml)$/i, '') || 'profile';
}
