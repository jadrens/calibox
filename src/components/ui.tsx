import { useAtom, useAtomValue } from 'jotai';
import { Check, CircleAlert, Info, Search, X } from 'lucide-react';
import { type ButtonHTMLAttributes, type ReactNode, useEffect, useRef, useState } from 'react';
import { useCore } from '~/app/useCore';
import { useI18n } from '~/i18n';
import { confirmAtom, dismissToast, toastsAtom } from '~/store/app';

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  kind?: 'primary' | 'danger' | 'quiet';
  small?: boolean;
  icon?: string;
};

export function Button({ kind, small, icon, className = '', ...rest }: ButtonProps) {
  const names = ['btn', kind, small && 'small', icon && 'icon', className].filter(Boolean).join(' ');
  return <button type="button" className={names} title={icon} aria-label={icon} {...rest} />;
}

export function Switch({
  checked,
  label,
  disabled,
  onChange,
}: {
  checked: boolean;
  label: string;
  disabled?: boolean;
  onChange: (next: boolean) => void;
}) {
  return (
    <button
      type="button"
      role="switch"
      className="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
    />
  );
}

export type Option<T extends string> = { value: T; label: ReactNode };

export function Segmented<T extends string>({
  value,
  label,
  options,
  onChange,
}: {
  value: T;
  label: string;
  options: Option<T>[];
  onChange: (next: T) => void;
}) {
  return (
    <div className="seg" role="radiogroup" aria-label={label}>
      {options.map((o) => (
        <button key={o.value} type="button" role="radio" aria-checked={o.value === value} onClick={() => onChange(o.value)}>
          {o.label}
        </button>
      ))}
    </div>
  );
}

export function Tabs<T extends string>({
  value,
  options,
  onChange,
}: {
  value: T;
  options: Option<T>[];
  onChange: (next: T) => void;
}) {
  return (
    <div className="tabs" role="tablist">
      {options.map((o) => (
        <button key={o.value} type="button" role="tab" aria-selected={o.value === value} onClick={() => onChange(o.value)}>
          {o.label}
        </button>
      ))}
    </div>
  );
}

export function Tag({ tone = '', children }: { tone?: 'success' | 'warning' | 'danger' | 'accent' | ''; children: ReactNode }) {
  return <span className={`tag ${tone}`}>{children}</span>;
}

export function SearchBox({ value, placeholder, onChange }: { value: string; placeholder: string; onChange: (next: string) => void }) {
  return (
    <label className="search">
      <Search size={14} />
      <input
        className="input"
        data-search-input="true"
        placeholder={placeholder}
        aria-label={placeholder}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
    </label>
  );
}

export function Page({ title, tools, fill, children }: { title: ReactNode; tools?: ReactNode; fill?: boolean; children: ReactNode }) {
  return (
    <>
      <header className="page-head">
        {typeof title === 'string' ? <h1>{title}</h1> : title}
        <div className="grow" />
        {tools}
      </header>
      <div className={`page-body ${fill ? 'fill' : ''}`}>{children}</div>
    </>
  );
}

export function Empty({ title, hint, children }: { title: string; hint?: string; children?: ReactNode }) {
  return (
    <div className="empty">
      <b>{title}</b>
      {hint && <span>{hint}</span>}
      {children}
    </div>
  );
}

export function CoreStopped({ title }: { title: string }) {
  const { tr } = useI18n();
  const { busy, start } = useCore();
  return (
    <Page title={title} fill>
      <Empty title={tr('内核没有运行', 'The core is not running')} hint={tr('启动后这里才有内容。', 'Start it to see this page.')}>
        <Button kind="primary" disabled={busy} onClick={() => void start()}>
          {tr('启动', 'Start')}
        </Button>
      </Empty>
    </Page>
  );
}

export function KeyValue({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="kv">
      <span>{label}</span>
      <span>{children}</span>
    </div>
  );
}

export function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
    </label>
  );
}

export function Modal({
  title,
  wide,
  onClose,
  footer,
  children,
}: {
  title: string;
  wide?: boolean;
  onClose: () => void;
  footer?: ReactNode;
  children: ReactNode;
}) {
  const { tr } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  close.current = onClose;
  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    const target = box.current?.querySelector<HTMLElement>('.modal-body input, .modal-body textarea, footer .primary');
    (target ?? box.current)?.focus();
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && close.current();
    window.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('keydown', onKey);
      before?.focus();
    };
  }, []);
  return (
    <div className="backdrop">
      <div ref={box} tabIndex={-1} className={`modal ${wide ? 'wide' : ''}`} role="dialog" aria-modal="true" aria-label={title}>
        <header>
          <h2 className="clip">{title}</h2>
          <Button kind="quiet" small icon={tr('关闭', 'Close')} onClick={onClose}>
            <X size={16} />
          </Button>
        </header>
        <div className="modal-body">{children}</div>
        {footer && <footer>{footer}</footer>}
      </div>
    </div>
  );
}

export function ConfirmHost() {
  const { tr } = useI18n();
  const [request, setRequest] = useAtom(confirmAtom);
  if (!request) return null;
  const close = () => setRequest(null);
  return (
    <Modal
      title={request.title}
      onClose={close}
      footer={
        <>
          <Button onClick={close}>{tr('取消', 'Cancel')}</Button>
          <Button
            kind="danger"
            onClick={() => {
              close();
              void request.run();
            }}
          >
            {request.action}
          </Button>
        </>
      }
    >
      <p className="muted">{request.body}</p>
    </Modal>
  );
}

export type MenuItem = { label: ReactNode; hint?: ReactNode; danger?: boolean; run: () => unknown };
export type MenuState = { x: number; y: number; items: MenuItem[] };

export function Menu({ menu, onClose }: { menu: MenuState; onClose: () => void }) {
  const box = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState({ left: menu.x, top: menu.y });
  useEffect(() => {
    const rect = box.current?.getBoundingClientRect();
    if (rect) {
      setPos({
        left: Math.max(8, Math.min(menu.x, window.innerWidth - rect.width - 8)),
        top: Math.max(8, Math.min(menu.y, window.innerHeight - rect.height - 8)),
      });
      box.current?.querySelector('button')?.focus();
    }
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [menu, onClose]);
  return (
    <>
      <div className="shade" onClick={onClose} />
      <div ref={box} className="menu" role="menu" style={pos}>
        {menu.items.map((item, i) => (
          <button
            key={i}
            type="button"
            role="menuitem"
            className={item.danger ? 'danger' : ''}
            onClick={() => {
              onClose();
              void item.run();
            }}
          >
            <span className="clip">{item.label}</span>
            {item.hint}
          </button>
        ))}
      </div>
    </>
  );
}

export function ToastHost() {
  const { tr } = useI18n();
  const toasts = useAtomValue(toastsAtom);
  return (
    <div className="toasts" aria-live="polite">
      {toasts.map((t) => (
        <div key={t.id} className="toast">
          {t.tone === 'success' ? (
            <Check size={15} color="var(--success)" />
          ) : t.tone === 'error' ? (
            <CircleAlert size={15} color="var(--danger)" />
          ) : (
            <Info size={15} color="var(--accent)" />
          )}
          <span>{t.message}</span>
          <button type="button" className="muted" aria-label={tr('关闭', 'Close')} onClick={() => dismissToast(t.id)}>
            <X size={14} />
          </button>
        </div>
      ))}
    </div>
  );
}
