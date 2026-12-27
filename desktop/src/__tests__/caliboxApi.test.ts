import { describe, expect, it } from 'bun:test';
import { buildHeaders, buildWsUrl, caliboxApi } from '~/api/calibox';

describe('caliboxApi helpers', () => {
  it('builds auth headers properly', () => {
    expect(buildHeaders({ baseURL: 'http://127.0.0.1:9090', secret: 'abc' }, true)).toEqual({
      'Content-Type': 'application/json',
      Authorization: 'Bearer abc',
    });
    expect(buildHeaders({ baseURL: 'http://127.0.0.1:9090' }, false)).toEqual({});
  });

  it('builds WebSocket URLs with token query param', () => {
    expect(
      buildWsUrl({ baseURL: 'http://127.0.0.1:9090/', secret: 's3cr3t' }, '/logs', {
        level: 'debug',
      }),
    ).toBe('ws://127.0.0.1:9090/logs?level=debug&token=s3cr3t');
    expect(buildWsUrl({ baseURL: 'https://example.com:9443' }, '/traffic')).toBe(
      'wss://example.com:9443/traffic',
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
});
