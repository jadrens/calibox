import type {
  CaInfo,
  CaliboxApiConfig,
  CaptureFramesPage,
  CaptureStatus,
  CaptureSummary,
  CapturedExchange,
  CapturedFrame,
  ConnectionsSnapshot,
  CreateRouteRule,
  DialersResponse,
  DnsQueryResponse,
  DynamicMitmRule,
  DynamicRouteRule,
  HistoryQuery,
  HistoryResponse,
  LogEntry,
  MemorySample,
  MitmHostsView,
  ProxiesResponse,
  RouteRulesView,
  RulesResponse,
  RuntimeOverridesResponse,
  StatsResponse,
  StatsScope,
  TrafficSample,
  UpdateRouteRule,
  UsersResponse,
  VersionInfo,
  WarningsResponse,
} from '~/types/calibox';

function trimSlash(url: string): string {
  return url.replace(/\/+$/, '');
}

export function buildHeaders(cfg: CaliboxApiConfig, hasJsonBody = false): Record<string, string> {
  const headers: Record<string, string> = {};
  if (hasJsonBody) headers['Content-Type'] = 'application/json';
  if (cfg.secret) headers['Authorization'] = `Bearer ${cfg.secret}`;
  return headers;
}

export function buildWsUrl(cfg: CaliboxApiConfig, path: string, extra?: Record<string, string>): string {
  const base = trimSlash(cfg.baseURL);
  const wsBase = base.replace(/^https:\/\//i, 'wss://').replace(/^http:\/\//i, 'ws://');
  const params = new URLSearchParams(extra);
  if (cfg.secret) params.set('token', cfg.secret);
  const qs = params.toString();
  return `${wsBase}${path}${qs ? `?${qs}` : ''}`;
}

async function readErr(res: Response): Promise<string> {
  try {
    const text = await res.text();
    if (!text) return `HTTP ${res.status}`;
    const parsed = JSON.parse(text) as { message?: string };
    return parsed.message || text;
  } catch {
    return `HTTP ${res.status}`;
  }
}

async function reqJson<T>(cfg: CaliboxApiConfig, path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${trimSlash(cfg.baseURL)}${path}`, {
    ...init,
    headers: {
      ...buildHeaders(cfg, Boolean(init?.body)),
      ...(init?.headers as Record<string, string> | undefined),
    },
  });
  if (!res.ok) throw new Error(await readErr(res));
  return (await res.json()) as T;
}

async function reqVoid(cfg: CaliboxApiConfig, path: string, init?: RequestInit): Promise<void> {
  const res = await fetch(`${trimSlash(cfg.baseURL)}${path}`, {
    ...init,
    headers: {
      ...buildHeaders(cfg, Boolean(init?.body)),
      ...(init?.headers as Record<string, string> | undefined),
    },
  });
  if (!res.ok) throw new Error(await readErr(res));
}

export function subscribeJsonWs<T>(
  cfg: CaliboxApiConfig,
  path: string,
  onData: (data: T) => void,
  extra?: Record<string, string>,
): () => void {
  let closed = false;
  let ws: WebSocket | undefined;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let retryDelay = 2000;

  const open = () => {
    if (closed) return;
    try {
      ws = new WebSocket(buildWsUrl(cfg, path, extra));
    } catch {
      return;
    }
    const socket = ws;
    socket.addEventListener('open', () => {
      if (ws === socket) retryDelay = 2000;
    });
    socket.addEventListener('message', (ev) => {
      if (closed || ws !== socket || typeof ev.data !== 'string') return;
      retryDelay = 2000;
      try {
        onData(JSON.parse(ev.data) as T);
      } catch {
        // ignore malformed frames
      }
    });
    socket.addEventListener('close', () => {
      if (ws === socket) ws = undefined;
      if (!closed) {
        const delay = retryDelay;
        retryDelay = Math.min(30_000, retryDelay * 2);
        timer = setTimeout(open, delay);
      }
    });
    socket.addEventListener('error', () => {
      try { socket.close(); } catch { /* ignore */ }
    });
  };
  open();
  return () => {
    closed = true;
    if (timer) clearTimeout(timer);
    if (ws) {
      try { ws.close(); } catch { /* ignore */ }
    }
  };
}

export const caliboxApi = {
  // Core info & warnings
  getVersion: (cfg: CaliboxApiConfig) => reqJson<VersionInfo>(cfg, '/version'),
  getWarnings: (cfg: CaliboxApiConfig) => reqJson<WarningsResponse>(cfg, '/warnings'),

  // Config & runtime overrides
  getConfigs: (cfg: CaliboxApiConfig) => reqJson<Record<string, unknown>>(cfg, '/configs'),
  patchConfigs: (cfg: CaliboxApiConfig, patch: Record<string, unknown>) =>
    reqVoid(cfg, '/configs', { method: 'PATCH', body: JSON.stringify(patch) }),
  reloadConfigs: (cfg: CaliboxApiConfig) =>
    reqVoid(cfg, '/configs', { method: 'PUT' }),
  getConfigOverrides: (cfg: CaliboxApiConfig) =>
    reqJson<RuntimeOverridesResponse>(cfg, '/configs/overrides'),
  deleteConfigOverride: (cfg: CaliboxApiConfig, key: string) =>
    reqVoid(cfg, `/configs/overrides/${encodeURIComponent(key)}`, { method: 'DELETE' }),
  clearConfigOverrides: (cfg: CaliboxApiConfig) =>
    reqVoid(cfg, '/configs/overrides', { method: 'DELETE' }),

  // Maintenance & Upgrades (calibox-core requires empty request body on these POST endpoints)
  restartCore: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/restart', { method: 'POST' }),
  notifyNetworkChanged: (cfg: CaliboxApiConfig) =>
    reqVoid(cfg, '/network/changed', { method: 'POST' }),
  upgradeCore: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/upgrade', { method: 'POST' }),
  upgradeGeo: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/upgrade/geo', { method: 'POST' }),
  upgradeUi: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/upgrade/ui', { method: 'POST' }),
  flushDns: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/cache/dns/flush', { method: 'POST' }),
  flushFakeIp: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/cache/fakeip/flush', { method: 'POST' }),
  queryDns: (cfg: CaliboxApiConfig, name: string, type = 'A') =>
    reqJson<DnsQueryResponse>(
      cfg,
      `/dns/query?${new URLSearchParams({ name: name.trim(), type }).toString()}`,
    ),

  // Proxies
  getProxies: (cfg: CaliboxApiConfig) => reqJson<ProxiesResponse>(cfg, '/proxies'),
  selectProxy: (cfg: CaliboxApiConfig, group: string, name: string) =>
    reqVoid(cfg, `/proxies/${encodeURIComponent(group)}`, {
      method: 'PUT',
      body: JSON.stringify({ name }),
    }),
  unpinGroup: (cfg: CaliboxApiConfig, group: string) =>
    reqVoid(cfg, `/proxies/${encodeURIComponent(group)}`, { method: 'DELETE' }),
  testProxyDelay: (
    cfg: CaliboxApiConfig,
    name: string,
    url = 'https://www.gstatic.com/generate_204',
    timeout = 5000,
  ) =>
    reqJson<{ delay?: number }>(
      cfg,
      `/proxies/${encodeURIComponent(name)}/delay?${new URLSearchParams({ url, timeout: String(timeout) }).toString()}`,
    ),
  testGroupDelay: (
    cfg: CaliboxApiConfig,
    group: string,
    url = 'https://www.gstatic.com/generate_204',
    timeout = 5000,
  ) =>
    reqJson<Record<string, number>>(
      cfg,
      `/group/${encodeURIComponent(group)}/delay?${new URLSearchParams({ url, timeout: String(timeout) }).toString()}`,
    ),

  // Dialers
  getDialers: (cfg: CaliboxApiConfig) => reqJson<DialersResponse>(cfg, '/dialers'),
  setDialer: (cfg: CaliboxApiConfig, name: string, choice: string) =>
    reqVoid(cfg, `/dialers/${encodeURIComponent(name)}`, {
      method: 'PUT',
      body: JSON.stringify({ name: choice }),
    }),
  resetDialer: (cfg: CaliboxApiConfig, name: string) =>
    reqVoid(cfg, `/dialers/${encodeURIComponent(name)}`, { method: 'DELETE' }),

  // Static & Dynamic Route Rules
  getRules: (cfg: CaliboxApiConfig) => reqJson<RulesResponse>(cfg, '/rules'),
  getRouteSlots: (cfg: CaliboxApiConfig) => reqJson<{ slots: string[] }>(cfg, '/route/slots'),
  getRouteRules: (cfg: CaliboxApiConfig) => reqJson<RouteRulesView>(cfg, '/route/rules'),
  createRouteRule: (cfg: CaliboxApiConfig, body: CreateRouteRule) =>
    reqJson<DynamicRouteRule>(cfg, '/route/rules', { method: 'POST', body: JSON.stringify(body) }),
  updateRouteRule: (cfg: CaliboxApiConfig, id: number, body: UpdateRouteRule) =>
    reqJson<DynamicRouteRule>(cfg, `/route/rules/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),
  deleteRouteRule: (cfg: CaliboxApiConfig, id: number) =>
    reqVoid(cfg, `/route/rules/${id}`, { method: 'DELETE' }),

  // Connections
  getConnections: (cfg: CaliboxApiConfig) => reqJson<ConnectionsSnapshot>(cfg, '/connections'),
  closeConnection: (cfg: CaliboxApiConfig, id: string) =>
    reqVoid(cfg, `/connections/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  closeAllConnections: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/connections', { method: 'DELETE' }),
  subscribeConnections: (cfg: CaliboxApiConfig, onData: (snap: ConnectionsSnapshot) => void) =>
    subscribeJsonWs<ConnectionsSnapshot>(cfg, '/connections', onData),

  // Stats, Traffic, Memory, Users
  getStats: (cfg: CaliboxApiConfig, scope: StatsScope = 'all') => reqJson<StatsResponse>(cfg, `/stats?scope=${scope}`),
  getStatsHistory: async (cfg: CaliboxApiConfig, query: HistoryQuery): Promise<HistoryResponse | null> => {
    const params = new URLSearchParams();
    for (const [name, value] of Object.entries(query)) if (value !== undefined) params.set(name, String(value));
    const res = await fetch(`${trimSlash(cfg.baseURL)}/stats/history?${params}`, { headers: buildHeaders(cfg) });
    if (res.status === 404 || res.status === 501) return null;
    if (!res.ok) throw new Error(await readErr(res));
    return (await res.json()) as HistoryResponse;
  },
  clearStatsHistory: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/stats/history', { method: 'DELETE' }),
  resetStats: (cfg: CaliboxApiConfig) => reqVoid(cfg, '/stats', { method: 'DELETE' }),
  getUsers: (cfg: CaliboxApiConfig) => reqJson<UsersResponse>(cfg, '/users'),
  subscribeTraffic: (cfg: CaliboxApiConfig, onData: (sample: TrafficSample) => void) =>
    subscribeJsonWs<TrafficSample>(cfg, '/traffic', onData),
  subscribeMemory: (cfg: CaliboxApiConfig, onData: (sample: MemorySample) => void) =>
    subscribeJsonWs<MemorySample>(cfg, '/memory', onData),

  // Logs
  subscribeLogs: (
    cfg: CaliboxApiConfig,
    level: string,
    onData: (entry: LogEntry) => void,
  ) =>
    subscribeJsonWs<{ type: string; payload: string }>(
      cfg,
      '/logs',
      (raw) => {
        if (!raw || typeof raw.payload !== 'string') return;
        const now = new Date();
        onData({
          id: `${now.getTime()}-${Math.random().toString(16).slice(2, 7)}`,
          time: now.toTimeString().slice(0, 8),
          type: raw.type || 'info',
          payload: raw.payload,
        });
      },
      level ? { level } : undefined,
    ),

  // Capture & MITM
  getCaptureStatus: (cfg: CaliboxApiConfig) => reqJson<CaptureStatus>(cfg, '/capture/status'),
  patchCaptureStatus: (
    cfg: CaliboxApiConfig,
    patch: { capture_enabled?: boolean; mitm_enabled?: boolean; max_connection_size?: number },
  ) =>
    reqJson<CaptureStatus>(cfg, '/capture/status', {
      method: 'PATCH',
      body: JSON.stringify(patch),
    }),
  getCaptureRequests: async (
    cfg: CaliboxApiConfig,
    query?: Record<string, string | number | boolean | undefined>,
  ): Promise<{ requests: CaptureSummary[] }> => {
    const sp = new URLSearchParams();
    if (query) {
      for (const [k, v] of Object.entries(query)) {
        if (v !== '' && v !== undefined) sp.set(k, String(v));
      }
    }
    const qs = sp.toString();
    return reqJson(cfg, `/capture/requests${qs ? `?${qs}` : ''}`);
  },
  getCaptureDetail: (cfg: CaliboxApiConfig, id: number) =>
    reqJson<CapturedExchange>(cfg, `/capture/requests/${id}`),
  getCaptureFrames: (cfg: CaliboxApiConfig, id: number, offset: number, limit: number) =>
    reqJson<CaptureFramesPage>(cfg, `/capture/requests/${id}/frames?offset=${offset}&limit=${limit}`),
  clearCaptureRequests: (cfg: CaliboxApiConfig) =>
    reqVoid(cfg, '/capture/requests', { method: 'DELETE' }),
  subscribeCapture: (
    cfg: CaliboxApiConfig,
    handlers: {
      onExchange?: (item: CaptureSummary) => void;
      onFrame?: (exchangeId: number, frame: CapturedFrame) => void;
      onLagged?: (skipped: number) => void;
    },
  ) =>
    subscribeJsonWs<Record<string, unknown>>(cfg, '/capture/ws', (msg) => {
      if (msg.type === 'exchange' && msg.data && typeof msg.data === 'object') {
        handlers.onExchange?.(msg.data as CaptureSummary);
      } else if (msg.type === 'frame' && msg.data && typeof msg.data === 'object') {
        const frame = msg.data as CapturedFrame;
        const exId = typeof msg.exchange_id === 'number' ? msg.exchange_id : frame.exchange_id;
        handlers.onFrame?.(exId, frame);
      } else if (msg.type === 'lagged') {
        handlers.onLagged?.(typeof msg.skipped === 'number' ? msg.skipped : 0);
      }
    }),
  getMitmCaInfo: (cfg: CaliboxApiConfig) => reqJson<CaInfo>(cfg, '/mitm/ca'),
  regenerateMitmCa: (cfg: CaliboxApiConfig) =>
    reqJson<CaInfo>(cfg, '/mitm/ca/regenerate', { method: 'POST' }),
  fetchMitmCaPem: async (cfg: CaliboxApiConfig): Promise<string> => {
    const res = await fetch(`${trimSlash(cfg.baseURL)}/mitm/ca.crt`, {
      headers: buildHeaders(cfg, false),
    });
    if (!res.ok) throw new Error(await readErr(res));
    return await res.text();
  },
  getMitmHosts: (cfg: CaliboxApiConfig) => reqJson<MitmHostsView>(cfg, '/mitm/hosts'),
  putMitmHosts: (cfg: CaliboxApiConfig, body: { hosts: string[]; excluded_hosts: string[] }) =>
    reqJson<MitmHostsView>(cfg, '/mitm/hosts', { method: 'PUT', body: JSON.stringify(body) }),
  getMitmRules: (cfg: CaliboxApiConfig) =>
    reqJson<{ rules: DynamicMitmRule[] }>(cfg, '/mitm/rules'),
  createMitmRule: (cfg: CaliboxApiConfig, body: Record<string, unknown>) =>
    reqJson<DynamicMitmRule>(cfg, '/mitm/rules', { method: 'POST', body: JSON.stringify(body) }),
  updateMitmRule: (cfg: CaliboxApiConfig, id: number, body: Record<string, unknown>) =>
    reqJson<DynamicMitmRule>(cfg, `/mitm/rules/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),
  deleteMitmRule: (cfg: CaliboxApiConfig, id: number) =>
    reqVoid(cfg, `/mitm/rules/${id}`, { method: 'DELETE' }),
};
