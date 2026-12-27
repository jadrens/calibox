import { describe, expect, it } from 'bun:test';
import type { CapturedConnection, CaptureSummary } from '~/types/calibox';
import { appendFrames, asText, byConnection, decodeBase64, hexDump, matches, merge, NO_FILTER } from '~/utils/capture';

const connection = (id: number, change: Partial<CapturedConnection> = {}): CapturedConnection => ({
  id,
  network: 'tcp',
  source: '192.0.2.1:5000',
  destination: 'example.org:443',
  started_ms: 1,
  ended_ms: null,
  close: null,
  closed_by: null,
  ...change,
});
const record = (id: number, change: Partial<CaptureSummary> = {}): CaptureSummary => ({
  id,
  timestamp: '',
  protocol: 'tls',
  method: 'STREAM',
  scheme: 'tls',
  host: 'example.org',
  url: 'tls://example.org:443',
  status: 0,
  duration_ms: 0,
  mitm: false,
  rewritten: false,
  matched_rules: [],
  request_size: 0,
  response_size: 0,
  frame_count: 0,
  captured_size: 0,
  limited: false,
  connection: connection(id),
  metadata: { process: 'curl', uid: 1000, as_name: 'Example Net' },
  error: null,
  ...change,
});

describe('capture records', () => {
  it('filters like the core', () => {
    const r = record(1);
    for (const change of [
      { search: 'EXAMPLE.org' },
      { search: '192.0.2.1' },
      { search: '1000' },
      { search: 'example net' },
      { protocol: 'https,tls' },
      { process: 'curl' },
      { open: true },
    ]) {
      expect([change, matches(r, { ...NO_FILTER, ...change })]).toEqual([change, true]);
    }
    for (const change of [{ search: '100' }, { protocol: 'https' }, { process: 'cur' }, { decrypted: true }]) {
      expect([change, matches(r, { ...NO_FILTER, ...change })]).toEqual([change, false]);
    }
    expect(matches(record(1, { connection: connection(1, { ended_ms: 5 }) }), { ...NO_FILTER, open: true })).toBe(false);
  });

  it('merges changes and drops what no longer matches', () => {
    const ended = record(2, { connection: connection(2, { ended_ms: 5 }) });
    const open = { ...NO_FILTER, open: true };
    const ids = (rows: CaptureSummary[]) => rows.map((r) => r.id);
    expect(ids(merge([record(2), record(1)], [ended, record(3)], open, 10))).toEqual([3, 1]);
    expect(ids(merge([record(2), record(1)], [record(3)], NO_FILTER, 2))).toEqual([3, 2]);
  });

  it('groups requests of one connection', () => {
    const rows = [record(4, { connection: connection(1) }), record(3), record(2, { connection: connection(1) }), record(1, { connection: null })];
    expect(byConnection(rows).map((g) => g.records.map((r) => r.id))).toEqual([[4, 2], [3], [1]]);
  });

  it('shows data as text or bytes', () => {
    const bytes = (text: string) => new TextEncoder().encode(text);
    expect(asText(bytes('你好\r\n'))).toBe('你好\r\n');
    expect(asText(bytes('你好').subarray(0, 5))).toBe('你');
    expect(asText(new Uint8Array([22, 3, 1]))).toBeNull();
    expect(asText(new Uint8Array([255, 65, 66]))).toBeNull();
    expect(hexDump(bytes('0123456789abcdef\n'))).toBe(
      '000000  30 31 32 33 34 35 36 37  38 39 61 62 63 64 65 66  0123456789abcdef\n' +
        `000010  0a${' '.repeat(48)}.`,
    );
  });

  it('does not add a frame twice and preserves array identity when unchanged', () => {
    const frame = (seq: number) => ({ seq }) as Parameters<typeof appendFrames>[0][number];
    const initial = [frame(1), frame(2)];
    expect(appendFrames(initial, [frame(1), frame(2)])).toBe(initial);
    expect(appendFrames(initial, [frame(2), frame(4)]).map((f) => f.seq)).toEqual([1, 2, 4]);
    expect(appendFrames(initial, [frame(3), frame(4), frame(5)], 3).map((f) => f.seq)).toEqual([3, 4, 5]);
  });

  it('decodes base64 payloads with optional prefix byte limit', () => {
    const raw = new Uint8Array(257);
    for (let i = 0; i < raw.length; i++) raw[i] = i & 0xff;
    let bin = '';
    for (const b of raw) bin += String.fromCharCode(b);
    const encoded = btoa(bin);

    expect([...decodeBase64(encoded)]).toEqual([...raw]);
    expect([...decodeBase64(encoded, 17)]).toEqual([...raw.subarray(0, 17)]);
    expect(decodeBase64('', 64).length).toBe(0);
  });
});
