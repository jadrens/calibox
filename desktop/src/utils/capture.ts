import type { CapturedFrame, CaptureSummary } from '~/types/calibox';

export interface CaptureFilter {
  search: string;
  /** Separated by commas, as in the API. */
  protocol: string;
  process: string;
  decrypted: boolean;
  open: boolean;
}

export const NO_FILTER: CaptureFilter = { search: '', protocol: '', process: '', decrypted: false, open: false };

export const isHttp = (r: { protocol: string }) => ['http', 'https', 'ws', 'wss'].includes(r.protocol);
export const isOpen = (r: CaptureSummary) => r.connection !== null && r.connection.ended_ms === null;
export const processOf = (r: CaptureSummary) => r.metadata?.process ?? '';

export function pathOf(r: CaptureSummary): string {
  return r.url.replace(/^\w+:\/\/[^/]+/, '') || '/';
}

/** The same decision as the core makes for `/capture/requests`, for records that arrive later. */
export function matches(r: CaptureSummary, filter: CaptureFilter): boolean {
  const m = r.metadata ?? {};
  const q = filter.search.trim().toLowerCase();
  const texts = [
    r.url, r.host, r.method, r.protocol, r.status > 0 ? String(r.status) : '', ...r.matched_rules,
    r.connection?.source, r.connection?.destination, m.process, m.process_path, m.rule, m.inbound, m.outbound,
    m.user, m.sni, m.query, m.destination_ip, m.as_name,
  ];
  return (
    (!filter.protocol || filter.protocol.split(',').includes(r.protocol)) &&
    (!filter.process || processOf(r) === filter.process) &&
    (!filter.decrypted || r.mitm) &&
    (!filter.open || isOpen(r)) &&
    (!q || texts.some((text) => text?.toLowerCase().includes(q)) || (m.uid !== undefined && String(m.uid) === q))
  );
}

/** Newest first. `changed` can have new and known records. */
export function merge(rows: CaptureSummary[], changed: Iterable<CaptureSummary>, filter: CaptureFilter, max: number): CaptureSummary[] {
  const byId = new Map(rows.map((r) => [r.id, r]));
  for (const r of changed) {
    if (matches(r, filter)) byId.set(r.id, r);
    else byId.delete(r.id);
  }
  return [...byId.values()].sort((a, b) => b.id - a.id).slice(0, max);
}

export interface CaptureGroup {
  key: string;
  records: CaptureSummary[];
}

/** One group for each connection, at the place of its newest record. */
export function byConnection(rows: CaptureSummary[]): CaptureGroup[] {
  const groups = new Map<string, CaptureGroup>();
  for (const r of rows) {
    const key = r.connection ? `c${r.connection.id}` : `r${r.id}`;
    const group = groups.get(key);
    if (group) group.records.push(r);
    else groups.set(key, { key, records: [r] });
  }
  return [...groups.values()];
}

export function decodeBase64(text: string): Uint8Array {
  return Uint8Array.from(atob(text), (c) => c.charCodeAt(0));
}

/** The payload as text, or `null` if it is binary. */
export function asText(data: Uint8Array): string | null {
  // The end can be cut within a character.
  const text = new TextDecoder().decode(data).replace(/\uFFFD{1,3}$/, '');
  return /[\u0000-\u0008\u000B\u000C\u000E-\u001A\u001C-\u001F\uFFFD]/.test(text) ? null : text;
}

export function hexDump(data: Uint8Array): string {
  const lines: string[] = [];
  for (let at = 0; at < data.length; at += 16) {
    const row = [...data.subarray(at, at + 16)];
    const hex = row.map((b) => b.toString(16).padStart(2, '0'));
    const left = hex.slice(0, 8).join(' ');
    const right = hex.slice(8).join(' ');
    const chars = row.map((b) => (b >= 0x20 && b < 0x7f ? String.fromCharCode(b) : '.')).join('');
    lines.push(`${at.toString(16).padStart(6, '0')}  ${left.padEnd(23)}  ${right.padEnd(23)}  ${chars}`);
  }
  return lines.join('\n');
}

export function appendFrames(frames: CapturedFrame[], more: CapturedFrame[]): CapturedFrame[] {
  const last = frames[frames.length - 1]?.seq ?? 0;
  return [...frames, ...more.filter((f) => f.seq > last)];
}
