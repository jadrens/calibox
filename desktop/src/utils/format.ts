import { msg, type Translate } from '~/i18n';
import type { ProxyItem, RuntimeWarning } from '~/types/calibox';

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let idx = 0;
  while (value >= 1024 && idx < units.length - 1) {
    value /= 1024;
    idx += 1;
  }
  return `${value >= 100 || idx === 0 ? value.toFixed(0) : value.toFixed(1)} ${units[idx]}`;
}

export function formatSpeedParts(bytesPerSec: number): { value: string; unit: string } {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) {
    return { value: '0', unit: 'B/s' };
  }
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s'];
  let v = bytesPerSec;
  let idx = 0;
  while (v >= 1024 && idx < units.length - 1) {
    v /= 1024;
    idx += 1;
  }
  return {
    value: v >= 100 || idx === 0 ? v.toFixed(0) : v.toFixed(1),
    unit: units[idx],
  };
}

export function formatSpeed(bytesPerSec: number): string {
  const { value, unit } = formatSpeedParts(bytesPerSec);
  return `${value} ${unit}`;
}

export function formatDuration(seconds: number, t: Translate): string {
  const s = Number.isFinite(seconds) && seconds > 0 ? Math.floor(seconds) : 0;
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (d > 0) return t('{0}d {1}h', d, h);
  if (h > 0) return t('{0}h {1}m', h, m);
  if (m > 0) return t('{0}m {1}s', m, s % 60);
  return t('{0}s', s);
}

export function delayColor(delay: number | undefined | null): string {
  if (delay === undefined || delay === null) return 'var(--on-surface-variant)';
  if (delay <= 0) return 'var(--danger)';
  if (delay <= 200) return 'var(--success)';
  if (delay <= 500) return 'var(--warning)';
  return 'var(--danger)';
}

export function latestDelay(item: ProxyItem | undefined): number | null {
  const last = item?.history?.[item.history.length - 1];
  return typeof last?.delay === 'number' ? last.delay : null;
}

export function resolveDelay(proxies: Record<string, ProxyItem>, name: string): number | null {
  let item: ProxyItem | undefined = proxies[name];
  for (let depth = 0; item?.now && depth < 8; depth++) item = proxies[item.now];
  return latestDelay(item);
}

/** The fastest result of several nodes, 0 if every tested one failed and null if none was tested. */
export function bestDelay(proxies: Record<string, ProxyItem>, names: string[]): number | null {
  const found = names.map((n) => resolveDelay(proxies, n)).filter((d) => d !== null);
  const passed = found.filter((d) => d > 0);
  return passed.length > 0 ? Math.min(...passed) : found.length > 0 ? 0 : null;
}

export function formatDelayText(delay: number | undefined | null, t: Translate): string {
  if (delay === undefined || delay === null) return '—';
  if (delay <= 0) return t('Timeout');
  return `${delay} ms`;
}

function parseDateSafe(isoOrEpoch: string | number | null | undefined): Date | null {
  if (isoOrEpoch === null || isoOrEpoch === undefined || isoOrEpoch === '') return null;
  const date =
    typeof isoOrEpoch === 'number'
      ? new Date(isoOrEpoch > 1e12 ? isoOrEpoch : isoOrEpoch * 1000)
      : new Date(isoOrEpoch);
  return Number.isNaN(date.getTime()) ? null : date;
}

export function formatDateYmd(date: Date): string {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, '0');
  const d = String(date.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

export function formatRelativeUpdate(
  isoOrEpoch: string | number | null | undefined,
  t: Translate,
  nowMs = Date.now(),
): string {
  const date = parseDateSafe(isoOrEpoch);
  if (!date) return '—';
  const diffSec = Math.max(0, Math.floor((nowMs - date.getTime()) / 1000));
  if (diffSec < 60) {
    return t('Updated just now');
  }
  if (diffSec < 3600) {
    const mins = Math.floor(diffSec / 60);
    return t('Updated {0} min ago', mins);
  }
  if (diffSec < 86400) {
    const hours = Math.floor(diffSec / 3600);
    return t('Updated {0} h ago', hours);
  }
  if (diffSec < 86400 * 30) {
    const days = Math.floor(diffSec / 86400);
    return t('Updated {0} d ago', days);
  }
  const ymd = formatDateYmd(date);
  return t('Updated {0}', ymd);
}

export function formatExpireDate(
  epochSecsOrIso: string | number | null | undefined,
  t: Translate,
  nowMs = Date.now(),
): string {
  const date = parseDateSafe(epochSecsOrIso);
  if (!date) return '';
  const ymd = formatDateYmd(date);
  if (date.getTime() < nowMs) {
    return t('Expired {0}', ymd);
  }
  return t('Expires {0}', ymd);
}

export function quotaBarColor(percent: number): string {
  if (percent > 95) return 'var(--danger)';
  if (percent > 80) return 'var(--warning)';
  return 'var(--primary)';
}

export function formatProfileSource(source: string, t: Translate): string {
  if (source === 'subscription') return t('Subscription');
  if (source === 'local') return t('Local');
  return source;
}

export function isPlaintextHttpUrl(raw: string | null | undefined): boolean {
  const trimmed = raw?.trim();
  if (!trimmed) return false;
  try {
    return new URL(trimmed).protocol === 'http:';
  } catch {
    return /^http:\/\//i.test(trimmed);
  }
}

export function isPrivateOrLoopbackHostname(hostname: string): boolean {
  const host = hostname.trim().replace(/^\[|\]$/g, '').toLowerCase();
  if (!host) return false;
  if (host === 'localhost' || host === '::1') return true;
  const v4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (v4) {
    const [a, b, c, d] = v4.slice(1).map(Number);
    if ([a, b, c, d].some((n) => n > 255)) return false;
    if (a === 127 || a === 10) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 169 && b === 254) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
    return false;
  }
  if (host.includes(':')) {
    if (host.startsWith('::ffff:')) {
      return isPrivateOrLoopbackHostname(host.slice(7));
    }
    const first = Number.parseInt(host.split(':')[0] || '0', 16);
    if (Number.isNaN(first)) return false;
    return (first & 0xfe00) === 0xfc00 || (first & 0xffc0) === 0xfe80;
  }
  return false;
}

export function isPublicPlaintextHttpUrl(raw: string | null | undefined): boolean {
  const trimmed = raw?.trim();
  if (!trimmed) return false;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === 'http:' && !isPrivateOrLoopbackHostname(parsed.hostname);
  } catch {
    return false;
  }
}

export function formatTunStackLabel(stack: string, t: Translate): string {
  switch (stack.toLowerCase()) {
    case 'smoltcp':
      return t('Userspace stack');
    case 'mixed':
      return t('Mixed stack');
    case 'system':
      return t('System stack');
    default:
      return stack;
  }
}

const TYPE_NAMES: Record<string, string> = {
  selector: msg('Manual Select'),
  select: msg('Manual Select'),
  urltest: msg('Auto Select'),
  'url-test': msg('Auto Select'),
  fallback: msg('Fallback'),
  loadbalance: msg('Load Balance'),
  'load-balance': msg('Load Balance'),
  relay: msg('Relay'),
  direct: msg('Direct'),
  directlab: msg('Direct Lab'),
  'direct-lab': msg('Direct Lab'),
  reject: msg('Reject'),
};

export function formatProxyType(type: string | undefined, t: Translate): string {
  if (!type) return t('Node');
  const name = TYPE_NAMES[type.toLowerCase()];
  return name ? t(name) : type;
}

/** Short names for the transports of the core whose own name is too long for a card. */
const TRANSPORT_NAMES: Record<string, string> = {
  'adtp-udp': 'Audp',
  'adtp-udp-obfs': 'Aobfs',
  'adtp-udp-quic': 'Aquic',
  'adtp-ftcp': 'AFtcp',
  'adtp-ftcp-tls': 'AFtls',
  'tcp-plug-obfs': 'obfs',
  'ws-plug-v2ray': 'v2ray',
  'tcp-plug-sip003': 'sip003',
  // Tsubasa: the transport with its look. Over Fake-TCP, both looks are TLS.
  'udp-quic': 'quic',
  faketcp: 'Ftcp',
  'faketcp-tls': 'Ftls',
  'faketcp-quic': 'Ftls',
};

/** Such as `VLESS AFtls`. Older cores send no transport. */
export function formatNodeType(type: string | undefined, transport: string | undefined, t: Translate): string {
  const name = formatProxyType(type, t);
  return transport ? `${name} ${TRANSPORT_NAMES[transport] ?? transport}` : name;
}

/** `L3`, `L4UT` or `L4T`. Older cores only send whether there is UDP. Groups have no layer. */
export function formatLayer(item: ProxyItem | undefined): string {
  if (!item || item.all) return '';
  return item.layer?.toUpperCase() ?? (item.udp ? 'UDP' : '');
}

const GROUP_TYPES = new Set(['Selector', 'URLTest', 'Fallback', 'LoadBalance', 'Relay']);

export function orderProxyGroups(
  proxiesMap: Record<string, ProxyItem>,
  outboundMode: 'rule' | 'global' | 'direct',
): ProxyItem[] {
  const allGroups = Object.values(proxiesMap).filter(
    (p) => !p.hidden && (GROUP_TYPES.has(p.type) || Boolean(p.all && p.all.length > 0)),
  );
  const filtered = allGroups.filter((g) => (g.name === 'GLOBAL' ? outboundMode === 'global' : true));
  const globalOrder = proxiesMap.GLOBAL?.all ?? [];
  const rank = new Map<string, number>();
  if (outboundMode === 'global') {
    rank.set('GLOBAL', -1);
  }
  globalOrder.forEach((name, idx) => {
    if (!rank.has(name)) rank.set(name, idx);
  });

  return filtered
    .map((item, origIdx) => ({
      item,
      order: rank.get(item.name) ?? 10_000 + origIdx,
    }))
    .sort((a, b) => a.order - b.order)
    .map((entry) => entry.item);
}

export function getWarningRequiredCaps(w: RuntimeWarning): string[] {
  return w['required-caps'] ?? w.required_caps ?? [];
}

export interface FormattedWarning {
  title: string;
  description: string;
  canAuthorize: boolean;
}

export function formatHumanWarning(
  w: RuntimeWarning,
  platform: string | undefined,
  t: Translate,
): FormattedWarning {
  const isWin = platform === 'windows';
  const isLinux = platform === 'linux';
  const caps = getWarningRequiredCaps(w);
  const requiresLinuxOnlyFeature =
    caps.some((c) => c.startsWith('linux')) ||
    (isWin && w.code === 'priv.tcp_cc.kernel_default' && w.target.startsWith('inbound:')) ||
    (isWin && w.code === 'priv.tproxy.skip');

  switch (w.code) {
    case 'priv.tcp_cc.kernel_default':
    case 'tcp_cc.not_loaded':
      return {
        title: t('Custom TCP congestion control inactive'),
        description: isWin
          ? t('Inbound custom TCP congestion control is unavailable on Windows; using the system default algorithm without affecting connectivity.')
          : t('Missing system privileges for custom TCP congestion control; using the kernel default algorithm. Authorize network privileges to enable it.'),
        canAuthorize: isLinux && !requiresLinuxOnlyFeature,
      };
    case 'priv.port.remap':
      return {
        title: t('Listening port automatically remapped'),
        description: t('Remapped privileged port {0} to {1}. Grant network privileges to bind ports below 1024.', w.from ?? '?', w.to ?? '?'),
        canAuthorize: isLinux,
      };
    case 'priv.port.skip':
    case 'priv.port.conflict_skip':
      return {
        title: t('Inbound listener skipped'),
        description: t('An inbound listener was skipped due to insufficient port privileges or a port conflict.'),
        canAuthorize: isLinux,
      };
    case 'priv.tun.disable':
    case 'priv.tun.strip_route':
    case 'priv.tun.inbound_removed':
      return {
        title: t('Virtual adapter (TUN) inactive'),
        description: isWin
          ? t('Virtual adapter takeover requires the elevated core service and Wintun driver. Authorize to set it up.')
          : t('Missing network administration privileges for TUN routing. Authorize capabilities and re-enable TUN.'),
        canAuthorize: isLinux || isWin,
      };
    case 'priv.adtp_ftcp.fallback_udp':
    case 'priv.adtp_ftcp.fallback_tcp':
      return {
        title: t('Fake-TCP transport fell back'),
        description: isWin
          ? t('Packet driver is not active; affected nodes automatically switched to standard transport.')
          : t('Missing raw socket capabilities; affected nodes fell back to standard transport.'),
        canAuthorize: isLinux || isWin,
      };
    case 'priv.adtp_ftcp.fallback_tcp_blocked':
    case 'priv.adtp_ftcp.disable':
      return {
        title: t('Accelerated outbound disabled'),
        description: t('An outbound requiring packet-driver privileges was disabled to prevent unencrypted fallback. Authorize privileges to restore it.'),
        canAuthorize: isLinux || isWin,
      };
    case 'priv.tproxy.skip':
      return {
        title: t('Transparent proxy inbound skipped'),
        description: isWin
          ? t('TPROXY is Linux-only and was skipped on Windows. Use System Proxy or Virtual Adapter instead.')
          : t('TPROXY inbound skipped due to missing CAP_NET_ADMIN privilege.'),
        canAuthorize: isLinux,
      };
    case 'priv.socket_bind.ignore_interface':
    case 'priv.socket_bind.ignore_mark':
      return {
        title: t('Interface or routing mark ignored'),
        description: t('Missing socket binding privileges; traffic will use the default system route.'),
        canAuthorize: isLinux,
      };
    case 'priv.icmp.local':
    case 'priv.icmp.blackhole':
      return {
        title: t('ICMP forwarding degraded'),
        description: t('ICMP echo forwarding was degraded due to missing raw socket privileges; normal proxy traffic is unaffected.'),
        canAuthorize: isLinux,
      };
    case 'priv.syn_bait.unsupported':
      return {
        title: t('SYN bait feature skipped'),
        description: t('Packet driver privileges are unavailable; SYN bait was skipped without interrupting normal connections.'),
        canAuthorize: isLinux || isWin,
      };
    default:
      return {
        title: t('Privileged feature degraded'),
        description: t('A low-level network feature was automatically degraded so the core can run without elevated privileges.'),
        canAuthorize: (isLinux || isWin) && !requiresLinuxOnlyFeature,
      };
  }
}
