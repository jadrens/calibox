import { describe, expect, it } from 'bun:test';
import { buildHeaders, buildWsUrl, caliboxApi, subscribeJsonWs } from '~/api/calibox';
import type { CaptureSummary, CapturedFrame, LogEntry } from '~/types/calibox';

class MockWebSocket {
  static instances: MockWebSocket[] = [];
  url: string;
  closed = false;
  private listeners = new Map<string, Array<(ev: { data?: unknown }) => void>>();

  constructor(url: string) {
    this.url = url;
    MockWebSocket.instances.push(this);
  }

  addEventListener(type: string, cb: (ev: { data?: unknown }) => void) {
    const list = this.listeners.get(type) ?? [];
    list.push(cb);
    this.listeners.set(type, list);
  }

  emit(type: string, ev: { data?: unknown } = {}) {
    for (const cb of this.listeners.get(type) ?? []) {
      cb(ev);
    }
  }

  close() {
    if (this.closed) return;
    this.closed = true;
    this.emit('close');
  }
}

describe('caliboxApi helpers & REST/WebSocket client', () => {
  it('builds auth headers properly', () => {
    expect(buildHeaders({ baseURL: 'http://127.0.0.1:9090', secret: 'abc' }, true)).toEqual({
      'Content-Type': 'application/json',
      Authorization: 'Bearer abc',
    });
    expect(buildHeaders({ baseURL: 'http://127.0.0.1:9090' }, false)).toEqual({});
  });

  it('builds WebSocket URLs with token query param and IPv6/TLS bases', () => {
    expect(
      buildWsUrl({ baseURL: 'http://127.0.0.1:9090/', secret: 's3cr3t' }, '/logs', {
        level: 'debug',
      }),
    ).toBe('ws://127.0.0.1:9090/logs?level=debug&token=s3cr3t');
    expect(buildWsUrl({ baseURL: 'https://[::1]:9443///' }, '/traffic')).toBe(
      'wss://[::1]:9443/traffic',
    );
  });

  it('sends empty request bodies for core lifecycle endpoints and reads capture records', async () => {
    const seen: Array<{ url: string; method?: string; body?: BodyInit | null }> = [];
    const origFetch = globalThis.fetch;
    globalThis.fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = typeof input === 'string' ? input : input.toString();
      seen.push({ url, method: init?.method, body: init?.body ?? null });
      if (url.includes('/capture/requests')) {
        return new Response(JSON.stringify({ requests: [{ id: 1, method: 'GET', host: 'a.test', url: '/x', status: 200 }] }), {
          status: 200,
          headers: { 'content-type': 'application/json' },
        });
      }
      return new Response(null, { status: 204 });
    }) as typeof fetch;

    try {
      const cfg = { baseURL: 'http://127.0.0.1:9090', secret: 'k' };
      await caliboxApi.restartCore(cfg);
      await caliboxApi.notifyNetworkChanged(cfg);
      await caliboxApi.upgradeGeo(cfg);
      await caliboxApi.reloadConfigs(cfg);
      const cap = await caliboxApi.getCaptureRequests(cfg);

      expect(seen[0]).toEqual({ url: 'http://127.0.0.1:9090/restart', method: 'POST', body: null });
      expect(seen[1]).toEqual({
        url: 'http://127.0.0.1:9090/network/changed',
        method: 'POST',
        body: null,
      });
      expect(seen[2]).toEqual({
        url: 'http://127.0.0.1:9090/upgrade/geo',
        method: 'POST',
        body: null,
      });
      expect(seen[3]).toEqual({
        url: 'http://127.0.0.1:9090/configs',
        method: 'PUT',
        body: null,
      });
      expect(cap.requests.length).toBe(1);
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  it('encodes special group/node/override names, handles 404/501 stats history, and surfaces JSON errors', async () => {
    const urls: string[] = [];
    const origFetch = globalThis.fetch;
    globalThis.fetch = (async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      urls.push(url);
      if (url.includes('step=1m')) {
        return new Response(null, { status: 404 });
      }
      if (url.includes('step=1h')) {
        return new Response(null, { status: 501 });
      }
      if (url.includes('step=1d')) {
        return new Response(JSON.stringify({ message: 'database locked' }), { status: 500 });
      }
      if (url.includes('/capture/requests?')) {
        return new Response(JSON.stringify({ requests: [{ id: 9 }] }), { status: 200 });
      }
      if (url.includes('/dns/query?')) {
        return new Response(JSON.stringify({ Answer: [] }), { status: 200 });
      }
      return new Response(JSON.stringify({ delay: 42 }), { status: 200 });
    }) as typeof fetch;

    try {
      const cfg = { baseURL: 'http://127.0.0.1:9090/', secret: 'tok' };
      await caliboxApi.selectProxy(cfg, '🇺🇸 US / Auto', 'HK #1 + IPLC');
      await caliboxApi.deleteConfigOverride(cfg, 'dns.fake-ip/filter');
      await caliboxApi.queryDns(cfg, '  example.com  ', 'AAAA');
      const cap = await caliboxApi.getCaptureRequests(cfg, {
        host: 'api.example.com',
        empty: '',
        skipped: undefined,
        limit: 50,
      });

      expect(urls[0]).toBe('http://127.0.0.1:9090/proxies/%F0%9F%87%BA%F0%9F%87%B8%20US%20%2F%20Auto');
      expect(urls[1]).toBe('http://127.0.0.1:9090/configs/overrides/dns.fake-ip%2Ffilter');
      expect(urls[2]).toBe('http://127.0.0.1:9090/dns/query?name=example.com&type=AAAA');
      expect(urls[3]).toBe('http://127.0.0.1:9090/capture/requests?host=api.example.com&limit=50');
      expect(cap.requests.length).toBe(1);

      expect(await caliboxApi.getStatsHistory(cfg, { step: '1m', scope: undefined })).toBeNull();
      expect(await caliboxApi.getStatsHistory(cfg, { step: '1h' })).toBeNull();
      await expect(caliboxApi.getStatsHistory(cfg, { step: '1d' })).rejects.toThrow(
        'database locked',
      );
    } finally {
      globalThis.fetch = origFetch;
    }
  });

  it('streams WebSocket JSON frames, ignores malformed payloads, and handles reconnect/unsubscribe', () => {
    const origWs = globalThis.WebSocket;
    const origSetTimeout = globalThis.setTimeout;
    const origClearTimeout = globalThis.clearTimeout;

    const scheduled: Array<() => void> = [];
    let clearedCount = 0;
    MockWebSocket.instances = [];
    globalThis.WebSocket = MockWebSocket as unknown as typeof WebSocket;
    globalThis.setTimeout = ((fn: () => void) => {
      scheduled.push(fn);
      return scheduled.length as unknown as ReturnType<typeof setTimeout>;
    }) as unknown as typeof setTimeout;
    globalThis.clearTimeout = (() => {
      clearedCount++;
    }) as unknown as typeof clearTimeout;

    try {
      const cfg = { baseURL: 'http://127.0.0.1:9090', secret: 'ws-key' };
      const traffic: Array<{ up: number; down: number }> = [];
      const unsub = subscribeJsonWs<{ up: number; down: number }>(cfg, '/traffic', (d) =>
        traffic.push(d),
      );

      expect(MockWebSocket.instances.length).toBe(1);
      const first = MockWebSocket.instances[0];
      expect(first.url).toBe('ws://127.0.0.1:9090/traffic?token=ws-key');

      first.emit('message', { data: '{"up":12,"down":34}' });
      first.emit('message', { data: '{malformed-json' });
      first.emit('message', { data: new Uint8Array([1, 2, 3]) });
      expect(traffic).toEqual([{ up: 12, down: 34 }]);

      // Error closes socket and schedules a reconnect timer
      first.emit('error');
      expect(first.closed).toBe(true);
      expect(scheduled.length).toBe(1);

      // Firing the reconnect timer opens a fresh WebSocket
      scheduled[0]();
      expect(MockWebSocket.instances.length).toBe(2);
      const second = MockWebSocket.instances[1];
      second.emit('message', { data: '{"up":99,"down":100}' });
      expect(traffic.length).toBe(2);

      // Unsubscribe closes active socket and prevents further reconnects
      second.close();
      expect(scheduled.length).toBe(2);
      unsub();
      expect(clearedCount).toBeGreaterThanOrEqual(1);
      scheduled[1]();
      expect(MockWebSocket.instances.length).toBe(2);

      // Test subscribeLogs and subscribeCapture multiplexers
      const logs: LogEntry[] = [];
      const unsubLogs = caliboxApi.subscribeLogs(cfg, 'warning', (entry) => logs.push(entry));
      const logSock = MockWebSocket.instances[2];
      expect(logSock.url).toContain('level=warning');
      logSock.emit('message', { data: '{"type":"warning","payload":"tun degraded"}' });
      logSock.emit('message', { data: '{"type":"info","payload":123}' });
      expect(logs.length).toBe(1);
      expect(logs[0].type).toBe('warning');
      expect(logs[0].payload).toBe('tun degraded');
      unsubLogs();

      const exchanges: CaptureSummary[] = [];
      const frames: Array<[number, CapturedFrame]> = [];
      const laggedCounts: number[] = [];
      const unsubCap = caliboxApi.subscribeCapture(cfg, {
        onExchange: (ex) => exchanges.push(ex),
        onFrame: (id, fr) => frames.push([id, fr]),
        onLagged: (skipped) => laggedCounts.push(skipped),
      });
      const capSock = MockWebSocket.instances[3];
      capSock.emit('message', {
        data: JSON.stringify({ type: 'exchange', data: { id: 7, host: 'example.org' } }),
      });
      capSock.emit('message', {
        data: JSON.stringify({
          type: 'frame',
          exchange_id: 7,
          data: { id: 1, exchange_id: 5, direction: 'out' },
        }),
      });
      capSock.emit('message', {
        data: JSON.stringify({
          type: 'frame',
          data: { id: 2, exchange_id: 8, direction: 'in' },
        }),
      });
      capSock.emit('message', {
        data: JSON.stringify({ type: 'lagged', skipped: 19 }),
      });
      expect(exchanges.length).toBe(1);
      expect(frames.map(([id]) => id)).toEqual([7, 8]);
      expect(laggedCounts).toEqual([19]);
      unsubCap();
    } finally {
      globalThis.WebSocket = origWs;
      globalThis.setTimeout = origSetTimeout;
      globalThis.clearTimeout = origClearTimeout;
    }
  });

  it('applies exponential reconnect backoff up to 30s and resets delay after open', () => {
    const origWs = globalThis.WebSocket;
    const origSetTimeout = globalThis.setTimeout;
    const origClearTimeout = globalThis.clearTimeout;

    const scheduled: Array<{ fn: () => void; ms: number }> = [];
    MockWebSocket.instances = [];
    globalThis.WebSocket = MockWebSocket as unknown as typeof WebSocket;
    globalThis.setTimeout = ((fn: () => void, ms?: number) => {
      scheduled.push({ fn, ms: ms ?? 0 });
      return scheduled.length as unknown as ReturnType<typeof setTimeout>;
    }) as unknown as typeof setTimeout;
    globalThis.clearTimeout = (() => {}) as unknown as typeof clearTimeout;

    try {
      const unsub = subscribeJsonWs({ baseURL: 'http://127.0.0.1:9090' }, '/traffic', () => {});
      for (let i = 0; i < 6; i++) {
        const cur = MockWebSocket.instances[MockWebSocket.instances.length - 1];
        cur.close();
        scheduled[scheduled.length - 1].fn();
      }
      expect(scheduled.map((s) => s.ms)).toEqual([2000, 4000, 8000, 16_000, 30_000, 30_000]);

      const active = MockWebSocket.instances[MockWebSocket.instances.length - 1];
      active.emit('open');
      active.close();
      expect(scheduled[scheduled.length - 1].ms).toBe(2000);
      unsub();
    } finally {
      globalThis.WebSocket = origWs;
      globalThis.setTimeout = origSetTimeout;
      globalThis.clearTimeout = origClearTimeout;
    }
  });
});
