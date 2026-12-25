import { describe, expect, it } from 'bun:test';
import { buildHeaders, buildWsUrl } from '~/api/calibox';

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
      buildWsUrl({ baseURL: 'http://127.0.0.1:9090/', secret: 's3cr3t' }, '/logs', { level: 'debug' }),
    ).toBe('ws://127.0.0.1:9090/logs?level=debug&token=s3cr3t');
    expect(buildWsUrl({ baseURL: 'https://example.com:9443' }, '/traffic')).toBe(
      'wss://example.com:9443/traffic',
    );
  });
});
