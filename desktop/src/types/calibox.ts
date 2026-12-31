export interface CaliboxApiConfig {
  baseURL: string;
  secret?: string;
}

export interface VersionInfo {
  version?: string;
  premium?: boolean;
  meta?: boolean;
}

export interface RuntimeWarning {
  code: string;
  severity: string;
  feature: string;
  target: string;
  required_caps?: string[];
  'required-caps'?: string[];
  action: string;
  from?: string;
  to?: string;
  message: string;
}

export interface WarningsCapabilities {
  'net-bind-service'?: boolean;
  'net-admin'?: boolean;
  'net-raw'?: boolean;
  bpf?: boolean;
  'tun-device'?: boolean;
  'linux-kernel-ebpf'?: boolean;
  'linux-tcp-cc'?: boolean;
  'linux-ftcp-tun'?: boolean;
  'windows-ftcp'?: boolean;
  'windows-ftcp-driver'?: boolean;
  'windows-tcp-cc-driver'?: boolean;
  'windows-windivert'?: boolean;
  'icmp-dgram'?: boolean;
  'inherited-tun-fd'?: boolean;
  [key: string]: unknown;
}

export interface WarningsResponse {
  warnings: RuntimeWarning[];
  capabilities?: WarningsCapabilities;
}

export interface DelayHistoryItem {
  time: string;
  delay: number;
}

export interface ProxyItem {
  name: string;
  type: string;
  all?: string[];
  now?: string;
  hidden?: boolean;
  fixed?: string;
  udp?: boolean;
  /** `l3`, `l4ut` or `l4t`. */
  layer?: string;
  /** Such as `adtp-ftcp-tls`. Absent if the protocol leaves no choice. */
  transport?: string;
  'switch-behavior'?: string;
  history?: DelayHistoryItem[];
}

export interface ProxiesResponse {
  proxies: Record<string, ProxyItem>;
}

export interface DialerGroup {
  name: string;
  all: string[];
  now: string;
}

export interface DialerInfo {
  name: string;
  default: string;
  override: string | null;
  selected: string;
  now: string;
  groups: DialerGroup[];
  locked?: boolean;
  candidates?: string[];
}

export interface DialersResponse {
  dialers: Record<string, DialerInfo>;
}

export interface RuleItem {
  type: string;
  payload: string;
  proxy: string;
}

export interface RulesResponse {
  rules: RuleItem[];
}

export interface DynamicRouteRule {
  id: number;
  rule: string;
  enabled: boolean;
  priority: number;
  slot: string;
  note: string | null;
  created_at: number;
  updated_at: number;
}

export interface RouteRulesView {
  slots: string[];
  rules: DynamicRouteRule[];
  inactive?: Array<{ id: number; reason: string }>;
}

export interface CreateRouteRule {
  rule: string;
  slot?: string;
  enabled?: boolean;
  priority?: number;
  note?: string;
}

export interface UpdateRouteRule {
  rule?: string;
  slot?: string;
  enabled?: boolean;
  priority?: number;
  note?: string | null;
}

export interface ConnectionMetadata {
  network: string;
  type: string;
  sourceIP: string;
  destinationIP: string;
  remoteDestination?: string;
  sourcePort: string;
  destinationPort: string;
  host: string;
  process?: string;
  processPath?: string;
  sniffHost?: string;
  uid?: number | null;
  gid?: number | null;
  mark?: number | null;
  user?: string | null;
  protocol?: string | null;
  asn?: number | null;
  asName?: string | null;
}

export interface ConnectionItem {
  id: string;
  metadata: ConnectionMetadata;
  upload: number;
  download: number;
  start: string;
  chains: string[];
  rule: string;
  rulePayload?: string;
}

export interface ConnectionsSnapshot {
  downloadTotal: number;
  uploadTotal: number;
  connections: ConnectionItem[];
}

export interface TrafficSample {
  up: number;
  down: number;
  upTotal?: number;
  downTotal?: number;
}

export interface MemorySample {
  inuse: number;
  oslimit: number;
}

export interface StatsConfigFlags {
  persist: boolean;
  history?: boolean;
  users: boolean;
  connections: boolean;
  apps: boolean;
}

export interface StatsBucket {
  key: string;
  upload: number;
  download: number;
  connections: number;
  active: number;
  uid?: number | null;
  process?: string;
}

export interface StatsResponse {
  config: StatsConfigFlags;
  startedAt?: string;
  uploadTotal: number;
  downloadTotal: number;
  up: number;
  down: number;
  activeConnections: number;
  closedConnections: number;
  totalConnections: number;
  outbounds: StatsBucket[];
  inbounds: StatsBucket[];
  apps: StatsBucket[];
  users: StatsBucket[];
  domains: StatsBucket[];
}

export type StatsScope = 'all' | 'runtime';
export type StatsKind = 'outbounds' | 'apps' | 'domains' | 'inbounds' | 'users';
export type HistoryStep = '5m' | '1h' | '1d';

export interface HistoryAmount {
  upload: number;
  download: number;
  connections: number;
}

export interface HistoryPoint extends HistoryAmount {
  start: string;
}

export interface HistoryResponse extends HistoryAmount {
  enabled: boolean;
  persist: boolean;
  step: HistoryStep;
  from: string;
  to: string;
  first: string | null;
  startedAt: string;
  points: HistoryPoint[];
  keys?: (HistoryAmount & { key: string })[];
}

export interface HistoryQuery {
  step: HistoryStep;
  from: string;
  to: string;
  scope: StatsScope;
  by?: StatsKind;
  key?: string;
  limit?: number;
}

export interface UserAccountStats {
  name: string;
  id: string | null;
  upload: number;
  download: number;
  limit: number | null;
  remaining: number | null;
  active: number;
}

export interface UsersResponse {
  users: Record<string, UserAccountStats>;
}

export interface CaptureStatus {
  capture_enabled: boolean;
  mitm_enabled: boolean;
  ca_fingerprint: string | null;
  ca_ready: boolean;
  ca_source?: string;
  hosts_count: number;
  rules_count: number;
  captured_count: number;
  max_entries: number;
  captured_size: number;
  max_connection_size: number;
  max_size: number;
}

export interface CapturedConnection {
  id: number;
  network: 'tcp' | 'udp' | 'icmp';
  source: string;
  destination: string;
  started_ms: number;
  ended_ms: number | null;
  close: 'fin' | 'rst' | 'timeout' | 'closed' | null;
  closed_by: 'client' | 'server' | null;
}

export interface CaptureMetadata {
  inbound?: string;
  outbound?: string;
  chains?: string[];
  rule?: string;
  user?: string;
  process?: string;
  process_path?: string;
  uid?: number;
  gid?: number;
  destination_ip?: string;
  asn?: number;
  as_name?: string;
  sni?: string | null;
  alpn?: string[] | string | null;
  tls_version?: string | null;
  quic_version?: string;
  query?: string;
  query_type?: string;
  client_banner?: string;
  server_banner?: string;
}

export interface CaptureSummary {
  id: number;
  timestamp: string;
  protocol: string;
  method: string;
  scheme: string;
  host: string;
  url: string;
  status: number;
  duration_ms: number;
  mitm: boolean;
  rewritten: boolean;
  matched_rules: string[];
  request_size: number;
  response_size: number;
  frame_count: number;
  captured_size: number;
  limited: boolean;
  connection: CapturedConnection | null;
  metadata?: CaptureMetadata;
  error: string | null;
}

export interface RewriteDiff {
  original_url?: string;
  rewritten_url?: string;
  original_request_headers?: [string, string][];
  rewritten_request_headers?: [string, string][];
  original_request_body?: string;
  rewritten_request_body?: string;
  original_response_headers?: [string, string][];
  rewritten_response_headers?: [string, string][];
  original_response_body?: string;
  rewritten_response_body?: string;
}

export interface CapturedExchange extends CaptureSummary {
  request_headers: [string, string][];
  response_headers: [string, string][];
  request_body: string | null;
  request_body_encoding: 'utf8' | 'base64' | 'none';
  request_body_truncated: boolean;
  response_body: string | null;
  response_body_encoding: 'utf8' | 'base64' | 'none';
  response_body_truncated: boolean;
  rewrite_diff?: RewriteDiff | null;
}

export interface CapturedFrame {
  exchange_id: number;
  seq: number;
  direction: string;
  timestamp_ms: number;
  protocol_tag: string;
  opcode?: string;
  fin?: boolean;
  summary: string;
  length: number;
  payload_base64: string;
  text_preview: string | null;
}

export interface CaptureFramesPage {
  exchange_id: number;
  total: number;
  offset: number;
  limit: number;
  frames: CapturedFrame[];
}

export interface CaInfo {
  source: string;
  common_name: string;
  fingerprint: string | null;
  not_before: string | null;
  not_after: string | null;
  ready: boolean;
}

export interface MitmHostsView {
  hosts: string[];
  excluded_hosts: string[];
  static_hosts: string[];
  static_excluded_hosts: string[];
}

export interface DynamicMitmRule {
  id: number;
  name: string;
  rule: string | null;
  kind: string | null;
  pattern: string | null;
  action: string | null;
  target: string | null;
  value: string | null;
  enabled: boolean;
  priority: number;
  note: string | null;
  created_at: number;
  updated_at: number;
}

export interface RuntimeOverrideItem {
  key: string;
  category: string;
  value: unknown;
  base_value?: unknown;
  active: boolean;
  updated_at: number;
}

export interface RuntimeOverridesResponse {
  persist_enabled: boolean;
  yaml_default: boolean;
  count: number;
  items: RuntimeOverrideItem[];
}

export interface DnsRecord {
  name: string;
  type: number;
  TTL: number;
  data: string;
}

export interface DnsQueryResponse {
  Status: number;
  TC: boolean;
  RD: boolean;
  RA: boolean;
  AD: boolean;
  CD: boolean;
  Answer?: DnsRecord[];
  Authority?: DnsRecord[];
}

export interface LogEntry {
  id: string;
  time: string;
  type: string;
  payload: string;
}
