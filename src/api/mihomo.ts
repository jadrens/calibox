import type {
  ConnectionsSnapshot,
  DelayResponse,
  DnsQueryResponse,
  LogEntry,
  LogLevel,
  MemoryPoint,
  MihomoConfig,
  MihomoConfigPatch,
  MihomoVersion,
  ProxiesResponse,
  ProxyProvidersResponse,
  RuleProvidersResponse,
  RulesResponse,
  TrafficPoint,
} from '~/types/mihomo';

export interface MihomoClientConfig {
  host: string;
  port: number;
  secret?: string;
}

export class MihomoApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = 'MihomoApiError';
    this.status = status;
  }
}

const WS_INITIAL_BACKOFF_MS = 1000;
const WS_MAX_BACKOFF_MS = 15000;

export function formatControllerHost(host: string): string {
  const trimmed = host.trim();
  if (!trimmed || trimmed === '0.0.0.0' || trimmed === '::' || trimmed === '[::]') {
    return '127.0.0.1';
  }
  const unwrapped =
    trimmed.startsWith('[') && trimmed.endsWith(']') ? trimmed.slice(1, -1).trim() : trimmed;
  if (!unwrapped || unwrapped === '::') {
    return '127.0.0.1';
  }
  return unwrapped.includes(':') ? `[${unwrapped}]` : unwrapped;
}

export class MihomoClient {
  private readonly baseUrl: string;
  private readonly wsBaseUrl: string;
  private readonly secret: string;

  constructor(config: MihomoClientConfig) {
    const cleanHost = formatControllerHost(config.host);
    this.baseUrl = `http://${cleanHost}:${config.port}`;
    this.wsBaseUrl = `ws://${cleanHost}:${config.port}`;
    this.secret = config.secret?.trim() ?? '';
  }

  private headers(extra?: Record<string, string>): HeadersInit {
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      ...extra,
    };
    if (this.secret) {
      headers.Authorization = `Bearer ${this.secret}`;
    }
    return headers;
  }

  private async request<T>(path: string, init: RequestInit = {}): Promise<T> {
    const res = await fetch(`${this.baseUrl}${path}`, {
      ...init,
      headers: this.headers(init.headers as Record<string, string> | undefined),
    });

    if (!res.ok) {
      let msg = `HTTP ${res.status}`;
      try {
        const body = (await res.json()) as { message?: string };
        if (body.message) msg = body.message;
      } catch {}
      throw new MihomoApiError(res.status, msg);
    }

    if (res.status === 204) {
      return undefined as T;
    }

    const text = await res.text();
    if (!text) {
      return undefined as T;
    }
    return JSON.parse(text) as T;
  }

  private buildWsUrl(path: string, params?: Record<string, string>): string {
    const url = new URL(`${this.wsBaseUrl}${path}`);
    if (this.secret) {
      url.searchParams.set('token', this.secret);
    }
    if (params) {
      for (const [k, v] of Object.entries(params)) {
        url.searchParams.set(k, v);
      }
    }
    return url.toString();
  }

  getVersion(): Promise<MihomoVersion> {
    return this.request<MihomoVersion>('/version');
  }

  getConfigs(): Promise<MihomoConfig> {
    return this.request<MihomoConfig>('/configs');
  }

  patchConfigs(patch: MihomoConfigPatch): Promise<void> {
    return this.request<void>('/configs', {
      method: 'PATCH',
      body: JSON.stringify(patch),
    });
  }

  putConfigs(opts: { path?: string; payload?: string; force?: boolean }): Promise<void> {
    const query = opts.force ? '?force=true' : '';
    return this.request<void>(`/configs${query}`, {
      method: 'PUT',
      body: JSON.stringify({
        ...(opts.path ? { path: opts.path } : {}),
        ...(opts.payload ? { payload: opts.payload } : {}),
      }),
    });
  }

  getProxies(): Promise<ProxiesResponse> {
    return this.request<ProxiesResponse>('/proxies');
  }

  selectProxy(groupName: string, proxyName: string): Promise<void> {
    return this.request<void>(`/proxies/${encodeURIComponent(groupName)}`, {
      method: 'PUT',
      body: JSON.stringify({ name: proxyName }),
    });
  }

  testProxyDelay(proxyName: string, url: string, timeoutMs: number): Promise<DelayResponse> {
    const params = new URLSearchParams({
      url,
      timeout: String(timeoutMs),
    });
    return this.request<DelayResponse>(
      `/proxies/${encodeURIComponent(proxyName)}/delay?${params.toString()}`
    );
  }

  testGroupDelay(
    groupName: string,
    url: string,
    timeoutMs: number
  ): Promise<Record<string, number>> {
    const params = new URLSearchParams({
      url,
      timeout: String(timeoutMs),
    });
    return this.request<Record<string, number>>(
      `/group/${encodeURIComponent(groupName)}/delay?${params.toString()}`
    );
  }

  getProxyProviders(): Promise<ProxyProvidersResponse> {
    return this.request<ProxyProvidersResponse>('/providers/proxies');
  }

  updateProxyProvider(name: string): Promise<void> {
    return this.request<void>(`/providers/proxies/${encodeURIComponent(name)}`, {
      method: 'PUT',
    });
  }

  healthcheckProxyProvider(name: string): Promise<void> {
    return this.request<void>(`/providers/proxies/${encodeURIComponent(name)}/healthcheck`);
  }

  getRules(): Promise<RulesResponse> {
    return this.request<RulesResponse>('/rules');
  }

  toggleRulesDisabled(patch: Record<number, boolean>): Promise<void> {
    return this.request<void>('/rules/disable', {
      method: 'PATCH',
      body: JSON.stringify(patch),
    });
  }

  getRuleProviders(): Promise<RuleProvidersResponse> {
    return this.request<RuleProvidersResponse>('/providers/rules');
  }

  updateRuleProvider(name: string): Promise<void> {
    return this.request<void>(`/providers/rules/${encodeURIComponent(name)}`, {
      method: 'PUT',
    });
  }

  queryDns(name: string, type = 'A'): Promise<DnsQueryResponse> {
    const params = new URLSearchParams({ name, type });
    return this.request<DnsQueryResponse>(`/dns/query?${params.toString()}`);
  }

  getConnections(): Promise<ConnectionsSnapshot> {
    return this.request<ConnectionsSnapshot>('/connections');
  }

  closeAllConnections(): Promise<void> {
    return this.request<void>('/connections', { method: 'DELETE' });
  }

  closeConnection(id: string): Promise<void> {
    return this.request<void>(`/connections/${encodeURIComponent(id)}`, { method: 'DELETE' });
  }

  upgradeGeo(): Promise<void> {
    return this.request<void>('/upgrade/geo', { method: 'POST' });
  }

  flushDnsCache(): Promise<void> {
    return this.request<void>('/cache/dns/flush', { method: 'POST' });
  }

  flushFakeIpCache(): Promise<void> {
    return this.request<void>('/cache/fakeip/flush', { method: 'POST' });
  }

  restartCore(): Promise<void> {
    return this.request<void>('/restart', { method: 'POST' });
  }

  upgradeCore(channel: 'release' | 'alpha' = 'release'): Promise<void> {
    return this.request<void>(`/upgrade?channel=${channel}`, { method: 'POST' });
  }

  private subscribeWs<T>(
    path: string,
    onData: (data: T) => void,
    onError?: (err: Event) => void,
    params?: Record<string, string>
  ): () => void {
    let closed = false;
    let ws: WebSocket | null = null;
    let reconnectTimer: ReturnType<typeof setTimeout> | null = null;
    let backoffMs = WS_INITIAL_BACKOFF_MS;

    const clearReconnectTimer = () => {
      if (reconnectTimer !== null) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
    };

    const detachSocket = (socket: WebSocket) => {
      socket.onopen = null;
      socket.onmessage = null;
      socket.onerror = null;
      socket.onclose = null;
    };

    const connect = () => {
      if (closed) return;
      const socket = new WebSocket(this.buildWsUrl(path, params));
      ws = socket;

      socket.onopen = () => {
        if (closed) {
          detachSocket(socket);
          socket.close();
          return;
        }
        backoffMs = WS_INITIAL_BACKOFF_MS;
      };

      socket.onmessage = (ev) => {
        if (closed) return;
        try {
          onData(JSON.parse(String(ev.data)) as T);
        } catch {}
      };

      socket.onerror = (ev) => {
        if (closed) return;
        onError?.(ev);
      };

      socket.onclose = () => {
        if (ws === socket) {
          ws = null;
        }
        if (closed) return;
        clearReconnectTimer();
        const delay = backoffMs;
        backoffMs = Math.min(backoffMs * 2, WS_MAX_BACKOFF_MS);
        reconnectTimer = setTimeout(() => {
          reconnectTimer = null;
          connect();
        }, delay);
      };
    };

    connect();

    return () => {
      if (closed) return;
      closed = true;
      clearReconnectTimer();
      const current = ws;
      ws = null;
      if (!current) return;
      current.onmessage = null;
      current.onerror = null;
      current.onclose = null;
      if (current.readyState === WebSocket.CONNECTING) {
        current.onopen = () => {
          current.onopen = null;
          current.close();
        };
      } else {
        current.onopen = null;
        if (current.readyState !== WebSocket.CLOSED) {
          current.close();
        }
      }
    };
  }

  subscribeTraffic(onData: (point: TrafficPoint) => void, onError?: (err: Event) => void): () => void {
    return this.subscribeWs<TrafficPoint>('/traffic', onData, onError);
  }

  subscribeMemory(onData: (point: MemoryPoint) => void, onError?: (err: Event) => void): () => void {
    return this.subscribeWs<MemoryPoint>('/memory', onData, onError);
  }

  subscribeLogs(
    level: LogLevel,
    onData: (entry: LogEntry) => void,
    onError?: (err: Event) => void
  ): () => void {
    return this.subscribeWs<LogEntry>('/logs', onData, onError, { level });
  }

  subscribeConnections(
    onData: (snap: ConnectionsSnapshot) => void,
    onError?: (err: Event) => void
  ): () => void {
    return this.subscribeWs<ConnectionsSnapshot>('/connections', onData, onError);
  }
}
