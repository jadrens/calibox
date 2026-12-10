import { afterEach, beforeEach, describe, expect, it, mock } from 'bun:test';
import { MihomoApiError, MihomoClient, formatControllerHost } from './mihomo';

describe('formatControllerHost', () => {
  it('normalizes empty and wildcard addresses to 127.0.0.1', () => {
    expect(formatControllerHost('')).toBe('127.0.0.1');
    expect(formatControllerHost('   ')).toBe('127.0.0.1');
    expect(formatControllerHost('0.0.0.0')).toBe('127.0.0.1');
    expect(formatControllerHost('::')).toBe('127.0.0.1');
    expect(formatControllerHost('[::]')).toBe('127.0.0.1');
  });

  it('preserves IPv4 and hostnames while trimming whitespace', () => {
    expect(formatControllerHost(' 192.168.1.10 ')).toBe('192.168.1.10');
    expect(formatControllerHost('localhost')).toBe('localhost');
  });

  it('wraps bare IPv6 and preserves bracketed IPv6 without double brackets', () => {
    expect(formatControllerHost('::1')).toBe('[::1]');
    expect(formatControllerHost('[::1]')).toBe('[::1]');
    expect(formatControllerHost('fe80::1')).toBe('[fe80::1]');
    expect(formatControllerHost('[fe80::1]')).toBe('[fe80::1]');
  });
});

describe('MihomoClient REST requests', () => {
  const originalFetch = globalThis.fetch;

  afterEach(() => {
    globalThis.fetch = originalFetch;
  });

  it('attaches Bearer token and URL-encodes proxy/group/connection names', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    globalThis.fetch = mock(async (input: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(input), init });
      return new Response(JSON.stringify({ delay: 42 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '::1', port: 9090, secret: 'my-secret' });
    await client.selectProxy('Proxy / Auto', 'HK 01 [Relay]');
    const delay = await client.testProxyDelay('HK 01', 'https://example.com/204', 3000);
    await client.closeConnection('conn/123');

    expect(delay.delay).toBe(42);
    expect(calls[0].url).toBe('http://[::1]:9090/proxies/Proxy%20%2F%20Auto');
    expect(calls[0].init?.method).toBe('PUT');
    expect((calls[0].init?.headers as Record<string, string> | undefined)?.Authorization).toBe(
      'Bearer my-secret'
    );
    expect(calls[1].url).toBe(
      'http://[::1]:9090/proxies/HK%2001/delay?url=https%3A%2F%2Fexample.com%2F204&timeout=3000'
    );
    expect(calls[2].url).toBe('http://[::1]:9090/connections/conn%2F123');
    expect(calls[2].init?.method).toBe('DELETE');
  });

  it('throws MihomoApiError with server message on non-ok response', async () => {
    globalThis.fetch = mock(async () => {
      return new Response(JSON.stringify({ message: 'all proxies timeout' }), { status: 504 });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '127.0.0.1', port: 9090 });
    await expect(client.testGroupDelay('Auto', 'https://example.com', 5000)).rejects.toBeInstanceOf(
      MihomoApiError
    );
  });

  it('falls back to HTTP status message on non-JSON error responses', async () => {
    globalThis.fetch = mock(async () => {
      return new Response('Bad Gateway', { status: 502 });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '127.0.0.1', port: 9090 });
    let caught: unknown;
    try {
      await client.getVersion();
    } catch (err) {
      caught = err;
    }
    expect(caught).toBeInstanceOf(MihomoApiError);
    expect((caught as MihomoApiError).status).toBe(502);
    expect((caught as MihomoApiError).message).toBe('HTTP 502');
  });

  it('sends config patch, cache flush, and upgrade core requests with expected methods', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    globalThis.fetch = mock(async (input: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(input), init });
      return new Response(null, { status: 204 });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '127.0.0.1', port: 9090 });
    await client.patchConfigs({ mode: 'rule', 'allow-lan': true });
    await client.flushDnsCache();
    await client.flushFakeIpCache();
    await client.closeAllConnections();
    await client.upgradeCore('alpha');

    expect(calls[0].url).toBe('http://127.0.0.1:9090/configs');
    expect(calls[0].init?.method).toBe('PATCH');
    expect(calls[0].init?.body).toBe(JSON.stringify({ mode: 'rule', 'allow-lan': true }));

    expect(calls[1].url).toBe('http://127.0.0.1:9090/cache/dns/flush');
    expect(calls[1].init?.method).toBe('POST');

    expect(calls[2].url).toBe('http://127.0.0.1:9090/cache/fakeip/flush');
    expect(calls[2].init?.method).toBe('POST');

    expect(calls[3].url).toBe('http://127.0.0.1:9090/connections');
    expect(calls[3].init?.method).toBe('DELETE');

    expect(calls[4].url).toBe('http://127.0.0.1:9090/upgrade?channel=alpha');
    expect(calls[4].init?.method).toBe('POST');
  });

  it('fetches rules, rule providers, updates rule provider, and queries DNS', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    globalThis.fetch = mock(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      const { pathname } = new URL(url);
      calls.push({ url, init });
      if (pathname === '/rules') {
        return new Response(
          JSON.stringify({
            rules: [{ type: 'DomainSuffix', payload: 'github.com', proxy: 'Proxy' }],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } }
        );
      }
      if (pathname === '/providers/rules') {
        return new Response(
          JSON.stringify({
            providers: {
              direct: {
                name: 'direct',
                type: 'Rule',
                behavior: 'domain',
                vehicleType: 'HTTP',
                ruleCount: 120,
              },
            },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } }
        );
      }
      if (pathname.startsWith('/providers/rules/')) {
        return new Response(null, { status: 204 });
      }
      if (pathname === '/dns/query') {
        return new Response(
          JSON.stringify({
            Status: 0,
            Answer: [{ name: 'example.com.', TTL: 300, type: 1, data: '93.184.216.34' }],
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } }
        );
      }
      return new Response('{}', { status: 200 });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '127.0.0.1', port: 9090, secret: 'sec' });

    const rulesRes = await client.getRules();
    expect(rulesRes.rules).toHaveLength(1);
    expect(rulesRes.rules[0].payload).toBe('github.com');

    const providersRes = await client.getRuleProviders();
    expect(providersRes.providers.direct.ruleCount).toBe(120);

    await client.updateRuleProvider('my/rule set');
    const dnsDefault = await client.queryDns('example.com');
    const dnsAaaa = await client.queryDns('example.com', 'AAAA');

    expect(dnsDefault.Status).toBe(0);
    expect(dnsDefault.Answer?.[0].data).toBe('93.184.216.34');
    expect(dnsAaaa.Status).toBe(0);

    expect(calls[0].url).toBe('http://127.0.0.1:9090/rules');
    expect(calls[0].init?.method).toBeUndefined();
    expect(calls[1].url).toBe('http://127.0.0.1:9090/providers/rules');
    expect(calls[2].url).toBe('http://127.0.0.1:9090/providers/rules/my%2Frule%20set');
    expect(calls[2].init?.method).toBe('PUT');
    expect(calls[3].url).toBe('http://127.0.0.1:9090/dns/query?name=example.com&type=A');
    expect(calls[4].url).toBe('http://127.0.0.1:9090/dns/query?name=example.com&type=AAAA');
  });

  it('toggles disabled rules via PATCH /rules/disable and healthchecks proxy providers with 204', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    globalThis.fetch = mock(async (input: string | URL | Request, init?: RequestInit) => {
      calls.push({ url: String(input), init });
      return new Response(null, { status: 204 });
    }) as unknown as typeof fetch;

    const client = new MihomoClient({ host: '127.0.0.1', port: 9090, secret: 'sec' });

    await client.toggleRulesDisabled({ 0: true, 3: false });
    await client.healthcheckProxyProvider('My Provider');

    expect(calls).toHaveLength(2);
    expect(calls[0].url).toBe('http://127.0.0.1:9090/rules/disable');
    expect(calls[0].init?.method).toBe('PATCH');
    expect(calls[0].init?.body).toBe(JSON.stringify({ 0: true, 3: false }));

    expect(calls[1].url).toBe('http://127.0.0.1:9090/providers/proxies/My%20Provider/healthcheck');
    expect(calls[1].init?.method).toBeUndefined();
  });
});

interface MockSocketInstance {
  url: string;
  readyState: number;
  onopen: ((ev: Event) => void) | null;
  onmessage: ((ev: MessageEvent) => void) | null;
  onerror: ((ev: Event) => void) | null;
  onclose: ((ev: CloseEvent) => void) | null;
  closeCalls: number;
  close: () => void;
}

describe('MihomoClient WebSocket subscriptions', () => {
  const originalWebSocket = globalThis.WebSocket;
  const originalSetTimeout = globalThis.setTimeout;
  const originalClearTimeout = globalThis.clearTimeout;

  let sockets: MockSocketInstance[] = [];
  let timers: Array<{ id: number; delay: number; fn: () => void; cleared: boolean }> = [];
  let nextTimerId = 1;

  beforeEach(() => {
    sockets = [];
    timers = [];
    nextTimerId = 1;

    class MockWebSocket {
      static readonly CONNECTING = 0;
      static readonly OPEN = 1;
      static readonly CLOSING = 2;
      static readonly CLOSED = 3;

      readonly url: string;
      readyState = 0;
      onopen: ((ev: Event) => void) | null = null;
      onmessage: ((ev: MessageEvent) => void) | null = null;
      onerror: ((ev: Event) => void) | null = null;
      onclose: ((ev: CloseEvent) => void) | null = null;
      closeCalls = 0;

      constructor(url: string) {
        this.url = url;
        sockets.push(this);
      }

      close() {
        this.closeCalls++;
        this.readyState = 3;
      }
    }

    globalThis.WebSocket = MockWebSocket as unknown as typeof WebSocket;
    globalThis.setTimeout = ((fn: () => void, delay = 0) => {
      const id = nextTimerId++;
      timers.push({ id, delay, fn, cleared: false });
      return id as unknown as ReturnType<typeof setTimeout>;
    }) as unknown as typeof setTimeout;
    globalThis.clearTimeout = ((id: ReturnType<typeof setTimeout>) => {
      const entry = timers.find((t) => t.id === (id as unknown as number));
      if (entry) entry.cleared = true;
    }) as unknown as typeof clearTimeout;
  });

  afterEach(() => {
    globalThis.WebSocket = originalWebSocket;
    globalThis.setTimeout = originalSetTimeout;
    globalThis.clearTimeout = originalClearTimeout;
  });

  it('reconnects with exponential backoff capped at 15000ms and resets on open', () => {
    const client = new MihomoClient({ host: '127.0.0.1', port: 9090, secret: 'tok' });
    const received: Array<{ up: number; down: number }> = [];
    const unsubscribe = client.subscribeTraffic((pt) => received.push(pt));

    expect(sockets).toHaveLength(1);
    expect(sockets[0].url).toBe('ws://127.0.0.1:9090/traffic?token=tok');

    // Trigger sequential closes without opening -> 1000, 2000, 4000, 8000, 15000, 15000
    const expectedDelays = [1000, 2000, 4000, 8000, 15000, 15000];
    for (let i = 0; i < expectedDelays.length; i++) {
      const current = sockets[sockets.length - 1];
      current.onclose?.({} as CloseEvent);
      const timer = timers[timers.length - 1];
      expect(timer.delay).toBe(expectedDelays[i]);
      timer.fn();
    }

    // Open succeeds -> resets backoff to 1000ms
    const active = sockets[sockets.length - 1];
    active.readyState = 1;
    active.onopen?.({} as Event);
    active.onmessage?.({ data: JSON.stringify({ up: 10, down: 20 }) } as MessageEvent);
    expect(received).toEqual([{ up: 10, down: 20 }]);

    active.onclose?.({} as CloseEvent);
    expect(timers[timers.length - 1].delay).toBe(1000);

    unsubscribe();
  });

  it('safely tears down CONNECTING socket on open and cancels pending reconnect timer', () => {
    const client = new MihomoClient({ host: '127.0.0.1', port: 9090 });
    const onData = mock(() => {});
    const unsubscribe = client.subscribeLogs('info', onData);

    expect(sockets).toHaveLength(1);
    expect(sockets[0].url).toBe('ws://127.0.0.1:9090/logs?level=info');
    expect(sockets[0].readyState).toBe(0); // CONNECTING

    unsubscribe();

    // Must not call close() immediately while CONNECTING
    expect(sockets[0].closeCalls).toBe(0);
    expect(sockets[0].onmessage).toBeNull();
    expect(sockets[0].onerror).toBeNull();
    expect(sockets[0].onclose).toBeNull();

    // Once socket opens, deferred close fires
    sockets[0].readyState = 1;
    sockets[0].onopen?.({} as Event);
    expect(sockets[0].closeCalls).toBe(1);
    expect(onData).not.toHaveBeenCalled();

    // Verify pending reconnect timer is cleared on unsubscribe
    const unsub2 = client.subscribeMemory(() => {});
    const sock2 = sockets[1];
    sock2.onclose?.({} as CloseEvent);
    expect(timers[timers.length - 1].cleared).toBe(false);
    unsub2();
    expect(timers[timers.length - 1].cleared).toBe(true);
  });

  it('subscribes to /connections WebSocket and delivers parsed ConnectionsSnapshot', () => {
    const client = new MihomoClient({ host: '127.0.0.1', port: 9090, secret: 'tok' });
    const snapshots: Array<{
      downloadTotal: number;
      uploadTotal: number;
      connections: Array<{ id: string }>;
    }> = [];
    const unsubscribe = client.subscribeConnections((snap) => {
      snapshots.push(snap);
    });

    expect(sockets).toHaveLength(1);
    expect(sockets[0].url).toBe('ws://127.0.0.1:9090/connections?token=tok');

    sockets[0].readyState = 1;
    sockets[0].onopen?.({} as Event);

    const payload = {
      downloadTotal: 1024,
      uploadTotal: 512,
      connections: [
        {
          id: 'conn-1',
          metadata: {
            network: 'tcp',
            type: 'HTTP',
            sourceIP: '127.0.0.1',
            destinationIP: '1.1.1.1',
            sourcePort: '50000',
            destinationPort: '443',
            host: 'example.com',
            dnsMode: 'normal',
          },
          upload: 100,
          download: 200,
          start: '2026-01-01T00:00:00Z',
          chains: ['Proxy'],
          rule: 'DomainSuffix',
          rulePayload: 'example.com',
        },
      ],
    };

    sockets[0].onmessage?.({ data: JSON.stringify(payload) } as MessageEvent);
    // Malformed payloads are ignored safely without throwing
    sockets[0].onmessage?.({ data: '{not-json' } as MessageEvent);

    expect(snapshots).toHaveLength(1);
    expect(snapshots[0].downloadTotal).toBe(1024);
    expect(snapshots[0].uploadTotal).toBe(512);
    expect(snapshots[0].connections[0].id).toBe('conn-1');

    unsubscribe();
    expect(sockets[0].closeCalls).toBe(1);
  });
});
