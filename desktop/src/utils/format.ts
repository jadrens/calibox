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

export function formatDuration(seconds: number, isZh = false): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return isZh ? '0 秒' : '0s';
  const s = Math.floor(seconds);
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  const rem = s % 60;
  if (isZh) {
    if (d > 0) return `${d} 天 ${h} 小时`;
    if (h > 0) return `${h} 小时 ${m} 分`;
    if (m > 0) return `${m} 分 ${rem} 秒`;
    return `${rem} 秒`;
  }
  if (d > 0) return `${d}d ${h}h`;
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m ${rem}s`;
  return `${rem}s`;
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

export function formatDelayText(delay: number | undefined | null, isZh: boolean): string {
  if (delay === undefined || delay === null) return '—';
  if (delay <= 0) return isZh ? '超时' : 'Timeout';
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
  isZh: boolean,
  nowMs = Date.now(),
): string {
  const date = parseDateSafe(isoOrEpoch);
  if (!date) return '—';
  const diffSec = Math.max(0, Math.floor((nowMs - date.getTime()) / 1000));
  if (diffSec < 60) {
    return isZh ? '刚刚更新' : 'Updated just now';
  }
  if (diffSec < 3600) {
    const mins = Math.floor(diffSec / 60);
    return isZh
      ? `${mins} 分钟前更新`
      : `Updated ${mins} ${mins === 1 ? 'min' : 'mins'} ago`;
  }
  if (diffSec < 86400) {
    const hours = Math.floor(diffSec / 3600);
    return isZh
      ? `${hours} 小时前更新`
      : `Updated ${hours} ${hours === 1 ? 'hour' : 'hours'} ago`;
  }
  if (diffSec < 86400 * 30) {
    const days = Math.floor(diffSec / 86400);
    return isZh
      ? `${days} 天前更新`
      : `Updated ${days} ${days === 1 ? 'day' : 'days'} ago`;
  }
  const ymd = formatDateYmd(date);
  return isZh ? `${ymd} 更新` : `Updated ${ymd}`;
}

export function formatExpireDate(
  epochSecsOrIso: string | number | null | undefined,
  isZh: boolean,
  nowMs = Date.now(),
): string {
  const date = parseDateSafe(epochSecsOrIso);
  if (!date) return '';
  const ymd = formatDateYmd(date);
  if (date.getTime() < nowMs) {
    return isZh ? `${ymd} 已到期` : `Expired ${ymd}`;
  }
  return isZh ? `${ymd} 到期` : `Expires ${ymd}`;
}

export function quotaBarColor(percent: number): string {
  if (percent > 95) return 'var(--danger)';
  if (percent > 80) return 'var(--warning)';
  return 'var(--primary)';
}

export function formatProfileSource(source: string, isZh: boolean): string {
  if (source === 'subscription') return isZh ? '订阅' : 'Subscription';
  if (source === 'local') return isZh ? '本地' : 'Local';
  return source;
}

export function formatTunStackLabel(stack: string, isZh: boolean): string {
  switch (stack.toLowerCase()) {
    case 'smoltcp':
      return isZh ? '用户态协议栈' : 'Userspace stack';
    case 'mixed':
      return isZh ? '混合协议栈' : 'Mixed stack';
    case 'system':
      return isZh ? '系统协议栈' : 'System stack';
    default:
      return stack;
  }
}

export function formatProxyType(type: string | undefined, isZh: boolean): string {
  if (!type) return isZh ? '节点' : 'Node';
  const key = type.toLowerCase();
  const zhMap: Record<string, string> = {
    selector: '手动选择',
    select: '手动选择',
    urltest: '自动选择',
    'url-test': '自动选择',
    fallback: '故障转移',
    loadbalance: '负载均衡',
    'load-balance': '负载均衡',
    relay: '链式代理',
    direct: '直连',
    directlab: '直连分片',
    'direct-lab': '直连分片',
    reject: '拒绝',
  };
  const enMap: Record<string, string> = {
    selector: 'Manual Select',
    select: 'Manual Select',
    urltest: 'Auto Select',
    'url-test': 'Auto Select',
    fallback: 'Fallback',
    loadbalance: 'Load Balance',
    'load-balance': 'Load Balance',
    relay: 'Relay',
    direct: 'Direct',
    directlab: 'Direct Lab',
    'direct-lab': 'Direct Lab',
    reject: 'Reject',
  };
  return (isZh ? zhMap[key] : enMap[key]) ?? type;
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
  isZh: boolean,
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
        title: isZh ? '自定义拥塞控制未启用' : 'Custom TCP congestion control inactive',
        description: isWin
          ? isZh
            ? '当前系统不支持入站自定义拥塞控制算法，已自动改用系统默认算法，不影响正常联网与代理速度。'
            : 'Inbound custom TCP congestion control is unavailable on Windows; using the system default algorithm without affecting connectivity.'
          : isZh
            ? '内核缺少加载拥塞控制所需的系统权限，已自动改用系统默认算法；如需启用可授予内核网络权限。'
            : 'Missing system privileges for custom TCP congestion control; using the kernel default algorithm. Authorize network privileges to enable it.',
        canAuthorize: isLinux && !requiresLinuxOnlyFeature,
      };
    case 'priv.port.remap':
      return {
        title: isZh ? '监听端口已自动调整' : 'Listening port automatically remapped',
        description: isZh
          ? `因缺少低位端口监听权限，已将 ${w.from ?? '原端口'} 自动改绑至 ${w.to ?? '高位端口'}；授权网络权限后可使用原端口。`
          : `Remapped privileged port ${w.from ?? ''} to ${w.to ?? ''}. Grant network privileges to bind ports below 1024.`,
        canAuthorize: isLinux,
      };
    case 'priv.port.skip':
    case 'priv.port.conflict_skip':
      return {
        title: isZh ? '部分本地入站未启动' : 'Inbound listener skipped',
        description: isZh
          ? '因缺少低位端口权限或端口已被占用，部分入站监听被跳过，请检查端口占用或授予网络权限。'
          : 'An inbound listener was skipped due to insufficient port privileges or a port conflict.',
        canAuthorize: isLinux,
      };
    case 'priv.tun.disable':
    case 'priv.tun.strip_route':
    case 'priv.tun.inbound_removed':
      return {
        title: isZh ? '虚拟网卡尚未生效' : 'Virtual adapter (TUN) inactive',
        description: isWin
          ? isZh
            ? '开启虚拟网卡需要管理员级内核服务与官方网卡驱动，点击授权即可自动完成配置。'
            : 'Virtual adapter takeover requires the elevated core service and Wintun driver. Authorize to set it up.'
          : isZh
            ? '内核缺少创建虚拟网卡与配置路由的权限，授权后重新开启虚拟网卡即可接管全局流量。'
            : 'Missing network administration privileges for TUN routing. Authorize capabilities and re-enable TUN.',
        canAuthorize: isLinux || isWin,
      };
    case 'priv.adtp_ftcp.fallback_udp':
    case 'priv.adtp_ftcp.fallback_tcp':
      return {
        title: isZh ? '加速传输已自动回退' : 'Fake-TCP transport fell back',
        description: isWin
          ? isZh
            ? '未以管理员服务模式加载驱动，相关节点已自动改用标准传输协议，连接仍可正常使用。'
            : 'Packet driver is not active; affected nodes automatically switched to standard transport.'
          : isZh
            ? '缺少原始套接字或网络管理权限，相关节点已自动改用标准传输协议；授权后可启用加速模式。'
            : 'Missing raw socket capabilities; affected nodes fell back to standard transport.',
        canAuthorize: isLinux || isWin,
      };
    case 'priv.adtp_ftcp.fallback_tcp_blocked':
    case 'priv.adtp_ftcp.disable':
      return {
        title: isZh ? '部分加速节点已暂停' : 'Accelerated outbound disabled',
        description: isZh
          ? '为避免缺少权限时明文回退，部分加速节点已暂时停用，授予内核权限后即可恢复。'
          : 'An outbound requiring packet-driver privileges was disabled to prevent unencrypted fallback. Authorize privileges to restore it.',
        canAuthorize: isLinux || isWin,
      };
    case 'priv.tproxy.skip':
      return {
        title: isZh ? '透明代理入站已略过' : 'Transparent proxy inbound skipped',
        description: isWin
          ? isZh
            ? '透明代理仅适用于 Linux 系统，当前系统已自动忽略该配置，请使用系统代理或虚拟网卡。'
            : 'TPROXY is Linux-only and was skipped on Windows. Use System Proxy or Virtual Adapter instead.'
          : isZh
            ? '缺少网络管理权限，已略过透明代理入站；授权系统网络权限后即可启用。'
            : 'TPROXY inbound skipped due to missing CAP_NET_ADMIN privilege.',
        canAuthorize: isLinux,
      };
    case 'priv.socket_bind.ignore_interface':
    case 'priv.socket_bind.ignore_mark':
      return {
        title: isZh ? '指定出口网卡未生效' : 'Interface or routing mark ignored',
        description: isZh
          ? '缺少底层套接字绑定权限，已自动改由系统默认路由发出流量。'
          : 'Missing socket binding privileges; traffic will use the default system route.',
        canAuthorize: isLinux,
      };
    case 'priv.icmp.local':
    case 'priv.icmp.blackhole':
      return {
        title: isZh ? '连通性探测降级' : 'ICMP forwarding degraded',
        description: isZh
          ? '缺少原始套接字权限，网络延迟测试命令改由本地应答或忽略，不影响网页与应用代理。'
          : 'ICMP echo forwarding was degraded due to missing raw socket privileges; normal proxy traffic is unaffected.',
        canAuthorize: isLinux,
      };
    case 'priv.syn_bait.unsupported':
      return {
        title: isZh ? '握手诱饵功能未启用' : 'SYN bait feature skipped',
        description: isZh
          ? '当前运行权限下未加载数据包驱动，已自动按配置略过该项，不影响常规连接。'
          : 'Packet driver privileges are unavailable; SYN bait was skipped without interrupting normal connections.',
        canAuthorize: isLinux || isWin,
      };
    default:
      return {
        title: isZh ? '部分高级特性已自动降级' : 'Privileged feature degraded',
        description: isZh
          ? '当前运行权限不支持配置中的某项底层网络功能，内核已自动降级以确保代理正常可用。'
          : 'A low-level network feature was automatically degraded so the core can run without elevated privileges.',
        canAuthorize: (isLinux || isWin) && !requiresLinuxOnlyFeature,
      };
  }
}
