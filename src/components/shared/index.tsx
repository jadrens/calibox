import { useAtomValue } from 'jotai';
import { X } from 'lucide-react';
import { useEffect, type ButtonHTMLAttributes, type ReactNode } from 'react';
import { useI18n } from '~/i18n';
import { toastsAtom } from '~/store/app';

export function Card({
  id,
  children,
  className = '',
  style,
}: {
  id?: string;
  children: ReactNode;
  className?: string;
  style?: React.CSSProperties;
}) {
  return (
    <section id={id} className={`m-card ${className}`} style={style}>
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
  variant?: 'primary' | 'tonal' | 'outline' | 'ghost' | 'danger';
  size?: 'default' | 'sm' | 'icon';
}

export function Button({
  variant = 'outline',
  size = 'default',
  className = '',
  type = 'button',
  title,
  ...rest
}: ButtonProps) {
  const sizeCls = size === 'sm' ? 'm-btn-sm' : size === 'icon' ? 'm-btn-icon' : '';
  const ariaLabel = rest['aria-label'] ?? (size === 'icon' ? title : undefined);
  return (
    <button
      type={type}
      title={title}
      aria-label={ariaLabel}
      className={`m-btn m-btn-${variant} ${sizeCls} ${className}`}
      {...rest}
    />
  );
}

export function Switch({
  checked,
  pending = false,
  onChange,
  disabled,
  ariaLabel,
  title,
}: {
  checked: boolean;
  pending?: boolean;
  onChange: (next: boolean) => void;
  disabled?: boolean;
  ariaLabel: string;
  title?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      title={title}
      disabled={disabled}
      className={`m-switch ${checked ? 'checked' : ''} ${checked && pending ? 'pending' : ''}`.trim()}
      onClick={() => onChange(!checked)}
    >
      <span className="m-switch-track">
        <span className="m-switch-thumb" />
      </span>
    </button>
  );
}

export function Badge({
  children,
  tone = 'default',
  className = '',
}: {
  children: ReactNode;
  tone?: 'default' | 'accent' | 'success' | 'warning' | 'danger';
  className?: string;
}) {
  const cls = tone === 'default' ? 'm-badge' : `m-badge m-badge-${tone}`;
  return <span className={`${cls} ${className}`.trim()}>{children}</span>;
}

export function Segmented<T extends string>({
  value,
  options,
  onChange,
  ariaLabel,
}: {
  value: T;
  options: Array<{ value: T; label: ReactNode }>;
  onChange: (next: T) => void;
  ariaLabel?: string;
}) {
  return (
    <div className="m-segmented" role="tablist" aria-label={ariaLabel}>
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
  const { t } = useI18n();

  useEffect(() => {
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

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
          <h3 style={{ margin: 0, fontSize: 15.5, fontWeight: 700 }}>{title}</h3>
          <Button
            size="icon"
            variant="ghost"
            title={t('common.close')}
            aria-label={t('common.close')}
            onClick={onClose}
          >
            <X size={16} />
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
  height = 62,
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
      aria-hidden="true"
      style={{ width: '100%', height: '100%', display: 'block' }}
    >
      <defs>
        <linearGradient id={gradId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={color} stopOpacity="0.24" />
          <stop offset="100%" stopColor={color} stopOpacity="0.02" />
        </linearGradient>
      </defs>
      <path d={area} fill={`url(#${gradId})`} />
      <path d={line} fill="none" stroke={color} strokeWidth="1.8" strokeLinejoin="round" />
    </svg>
  );
}

export function EmptyState({
  icon,
  title,
  hint,
  action,
}: {
  icon?: ReactNode;
  title: ReactNode;
  hint?: ReactNode;
  action?: ReactNode;
}) {
  return (
    <div className="empty-state">
      {icon}
      <div style={{ fontWeight: 600, color: 'var(--text)' }}>{title}</div>
      {hint && <div style={{ fontSize: 12.5, maxWidth: 440 }}>{hint}</div>}
      {action && <div style={{ marginTop: 6 }}>{action}</div>}
    </div>
  );
}

export function KeyValueRow({ label, value }: { label: ReactNode; value: ReactNode }) {
  return (
    <div className="kv-row">
      <span style={{ color: 'var(--text-muted)', flexShrink: 0 }}>{label}</span>
      <span className="tabular" style={{ fontWeight: 500, textAlign: 'right', minWidth: 0, wordBreak: 'break-all' }}>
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
