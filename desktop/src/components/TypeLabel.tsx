import {
  ArrowRight,
  Ban,
  Gauge,
  Link2,
  Lock,
  type LucideIcon,
  Plug,
  Pointer,
  Rocket,
  Scale,
  Shield,
  ShieldCheck,
  Terminal,
  Zap,
} from 'lucide-react';
import { useI18n } from '~/i18n';
import { formatNodeType } from '~/utils/format';

const ICONS: [RegExp, LucideIcon][] = [
  [/^select/, Pointer],
  [/^url-?test/, Gauge],
  [/^fallback/, Shield],
  [/^load-?balance/, Scale],
  [/^relay/, Link2],
  [/^direct/, ArrowRight],
  [/^reject/, Ban],
  [/^(vmess|vless)/, Zap],
  [/^trojan/, Shield],
  [/^(hysteria|hy2|tuic|adtp|tsubasa)/, Rocket],
  [/^(wireguard|tailscale)/, ShieldCheck],
  [/^(socks|http)/, Plug],
  [/^ssh/, Terminal],
  [/^(shadowsocks|ss|snell|anytls|mieru)/, Lock],
];

export function TypeLabel({ type, transport }: { type: string | undefined; transport?: string }) {
  const { t } = useI18n();
  const Icon = ICONS.find(([re]) => re.test((type ?? '').toLowerCase()))?.[1];
  return (
    <>
      {Icon && <Icon size={12} aria-hidden="true" />}
      <span className="clip">{formatNodeType(type, transport, t)}</span>
    </>
  );
}
