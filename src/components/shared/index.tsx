import { useAtomValue } from 'jotai';
import type { ButtonHTMLAttributes, ReactNode } from 'react';
import { toastsAtom } from '~/store/app';

export function Card({
  children,
  className = '',
  style,
}: {
  children: ReactNode;
  className?: string;
  style?: React.CSSProperties;
}) {
  return (
    <section className={`m-card ${className}`} style={style}>
      {children}
    </section>
  );
}

export function CardHeader({
  icon,
  title,
  subtitle,
  action,
}: {
  icon?: ReactNode;
  title: ReactNode;
  subtitle?: ReactNode;
  action?: ReactNode;
}) {
  return (
    <div className="m-card-header">
      <div className="m-card-title-wrap">
        {icon && <div className="m-card-icon">{icon}</div>}
        <div>
          <h3 className="m-card-title">{title}</h3>
          {subtitle && <p className="m-card-sub">{subtitle}</p>}
        </div>
      </div>
      {action}
    </div>
  );
}

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'tonal' | 'outline' | 'danger';
  size?: 'default' | 'sm' | 'icon';
}

export function Button({
  variant = 'outline',
  size = 'default',
  className = '',
  type = 'button',
  ...rest
}: ButtonProps) {
  const sizeCls = size === 'sm' ? 'm-btn-sm' : size === 'icon' ? 'm-btn-icon' : '';
  return <button type={type} className={`m-btn m-btn-${variant} ${sizeCls} ${className}`} {...rest} />;
}

export function Switch({
  checked,
  onChange,
  disabled,
  ariaLabel,
}: {
  checked: boolean;
  onChange: (next: boolean) => void;
  disabled?: boolean;
  ariaLabel?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      disabled={disabled}
      className={`m-switch ${checked ? 'checked' : ''}`}
      onClick={() => onChange(!checked)}
    >
      <span className="m-switch-thumb" />
    </button>
  );
}

export function Badge({
  children,
  tone = 'default',
}: {
  children: ReactNode;
  tone?: 'default' | 'accent' | 'success' | 'warning' | 'danger';
}) {
  const cls = tone === 'default' ? 'm-badge' : `m-badge m-badge-${tone}`;
  return <span className={cls}>{children}</span>;
}

export function Segmented<T extends string>({
  value,
  options,
  onChange,
}: {
  value: T;
  options: Array<{ value: T; label: ReactNode }>;
  onChange: (next: T) => void;
}) {
  return (
    <div className="m-segmented" role="tablist">
      {options.map((opt) => (
        <button
          key={opt.value}
          type="button"
          role="tab"
          aria-selected={value === opt.value}
          className={`m-segmented-item ${value === opt.value ? 'active' : ''}`}
          onClick={() => onChange(opt.value)}
        >
          {opt.label}
        </button>
      ))}
    </div>
  );
}

export function Modal({
  title,
  onClose,
  wide,
  children,
  footer,
}: {
  title: ReactNode;
  onClose: () => void;
  wide?: boolean;
  children: ReactNode;
  footer?: ReactNode;
}) {
  return (
    <div
      className="m-modal-backdrop"
      role="dialog"
      aria-modal="true"
      onClick={(e) => {
        if (e.target === e.currentTarget) onClose();
      }}
    >
      <div className={`m-modal ${wide ? 'm-modal-wide' : ''}`}>
        <div
          style={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            marginBottom: 14,
            gap: 12,
          }}
        >
          <h3 style={{ margin: 0, fontSize: 16, fontWeight: 700 }}>{title}</h3>
          <Button size="sm" variant="outline" onClick={onClose}>
            ✕
          </Button>
        </div>
        {children}
        {footer && (
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 16 }}>
            {footer}
          </div>
        )}
      </div>
    </div>
  );
}

export function Sparkline({
  values,
  color,
  height = 70,
}: {
  values: number[];
  color: string;
  height?: number;
}) {
  const width = 280;
  const max = Math.max(1024, ...values);
  const pts = values.length > 1 ? values : [0, ...values];
  const step = width / Math.max(1, pts.length - 1);
  const coords = pts.map((v, i) => {
    const x = i * step;
    const y = height - 4 - (v / max) * (height - 12);
    return `${x.toFixed(1)},${y.toFixed(1)}`;
  });
  const line = `M${coords.join(' L')}`;
  const area = `${line} L${width},${height} L0,${height} Z`;
  const gradId = `sp-${color.replace(/[^a-zA-Z0-9]/g, '')}`;

  return (
    <svg
      viewBox={`0 0 ${width} ${height}`}
      preserveAspectRatio="none"
      style={{ width: '100%', height: '100%', display: 'block' }}
    >
      <defs>
        <linearGradient id={gradId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={color} stopOpacity="0.28" />
          <stop offset="100%" stopColor={color} stopOpacity="0.02" />
        </linearGradient>
      </defs>
      <path d={area} fill={`url(#${gradId})`} />
      <path d={line} fill="none" stroke={color} strokeWidth="2" strokeLinejoin="round" />
    </svg>
  );
}

export function EmptyState({ icon, title, hint }: { icon?: ReactNode; title: ReactNode; hint?: ReactNode }) {
  return (
    <div className="empty-state">
      {icon}
      <div style={{ fontWeight: 600, color: 'var(--text)' }}>{title}</div>
      {hint && <div style={{ fontSize: 12 }}>{hint}</div>}
    </div>
  );
}

export function KeyValueRow({ label, value }: { label: ReactNode; value: ReactNode }) {
  return (
    <div className="kv-row">
      <span style={{ color: 'var(--text-muted)' }}>{label}</span>
      <span className="tabular" style={{ fontWeight: 500, textAlign: 'right' }}>
        {value}
      </span>
    </div>
  );
}

export function ToastHost() {
  const toasts = useAtomValue(toastsAtom);
  if (toasts.length === 0) return null;
  return (
    <div className="m-toast-host" aria-live="polite">
      {toasts.map((toast) => (
        <div key={toast.id} className={`m-toast m-toast-${toast.tone}`}>
          {toast.message}
        </div>
      ))}
    </div>
  );
}
