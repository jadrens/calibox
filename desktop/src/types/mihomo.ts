export interface MihomoVersion {
  version: string;
  meta?: boolean;
  premium?: boolean;
}

export type OutboundMode = 'rule' | 'global' | 'direct';
export type LogLevel = 'silent' | 'error' | 'warning' | 'info' | 'debug';
export type TunStack = 'system' | 'gvisor' | 'mixed';

export interface MihomoTunConfig {
  enable: boolean;
  stack?: TunStack | string;
  device?: string;
  'auto-route'?: boolean;
  'auto-detect-interface'?: boolean;
  'dns-hijack'?: string[];
  'inet4-address'?: string[];
}

export interface MihomoConfig {
  port: number;
  'socks-port': number;
  'redir-port'?: number;
  'tproxy-port'?: number;
  'mixed-port': number;
  'allow-lan': boolean;
  'bind-address'?: string;
  mode: OutboundMode | string;
  'mode-list'?: string[];
  'log-level': LogLevel | string;
  ipv6: boolean;
  sniffing?: boolean;
  tun?: MihomoTunConfig;
}

export interface MihomoConfigPatch {
  port?: number;
  'socks-port'?: number;
  'redir-port'?: number;
  'tproxy-port'?: number;
  'mixed-port'?: number;
  'allow-lan'?: boolean;
  mode?: OutboundMode | string;
  'log-level'?: LogLevel | string;
  ipv6?: boolean;
  sniffing?: boolean;
  tun?: Partial<MihomoTunConfig>;
}

export interface ProxyDelayHistoryItem {
  time: string;
  delay: number;
}

export interface ProxyNode {
  name: string;
  type: string;
  udp?: boolean;
  xudp?: boolean;
  tfo?: boolean;
  mptcp?: boolean;
  smux?: boolean;
  history: ProxyDelayHistoryItem[];
  all?: string[];
  now?: string;
  extra?: Record<string, { alive?: boolean; delay?: number }>;
  alive?: boolean;
}

export interface ProxiesResponse {
  proxies: Record<string, ProxyNode>;
}

export interface DelayResponse {
  delay: number;
}

export interface SubscriptionInfo {
  Upload?: number;
  Download?: number;
  Total?: number;
  Expire?: number;
}

export interface ProxyProvider {
  name: string;
  type: string;
  vehicleType: string;
  proxies: ProxyNode[];
  updatedAt?: string;
  subscriptionInfo?: SubscriptionInfo;
}

export interface ProxyProvidersResponse {
  providers: Record<string, ProxyProvider>;
}

export interface ConnectionMetadata {
  network: string;
  type: string;
  sourceIP: string;
  destinationIP: string;
  sourcePort: string;
  destinationPort: string;
  inboundIP?: string;
  inboundPort?: string;
  inboundName?: string;
  inboundUser?: string;
  host: string;
  dnsMode?: string;
  uid?: number;
  process?: string;
  processPath?: string;
  specialProxy?: string;
  specialRules?: string;
  remoteDestination?: string;
  sniffHost?: string;
}

export interface ConnectionItem {
  id: string;
  metadata: ConnectionMetadata;
  upload: number;
  download: number;
  start: string;
  chains: string[];
  rule: string;
  rulePayload: string;
}

export interface ConnectionsSnapshot {
  downloadTotal: number;
  uploadTotal: number;
  connections: ConnectionItem[];
  memory?: number;
}

export interface TrafficPoint {
  up: number;
  down: number;
}

export interface MemoryPoint {
  inuse: number;
  oslimit: number;
}

export interface LogEntry {
  type: LogLevel | string;
  payload: string;
  time?: string;
}

export interface MihomoRule {
  type: string;
  payload: string;
  proxy: string;
  size?: number;
  extra?: {
    disabled?: boolean;
    hitCount?: number;
    hitAt?: string;
  };
}

export interface RulesResponse {
  rules: MihomoRule[];
}

export interface RuleProvider {
  name: string;
  type: string;
  behavior: string;
  vehicleType: string;
  format?: string;
  ruleCount: number;
  updatedAt?: string;
}

export interface RuleProvidersResponse {
  providers: Record<string, RuleProvider>;
}

export interface DnsQueryAnswer {
  name: string;
  TTL: number;
  type: number;
  data: string;
}

export interface DnsQueryResponse {
  Status: number;
  Answer?: DnsQueryAnswer[];
}
