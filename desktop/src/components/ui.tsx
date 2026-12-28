import { useAtom, useAtomValue } from 'jotai';
import { Check, ChevronDown, CircleAlert, Download, Info, Search, X } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { type ButtonHTMLAttributes, type KeyboardEvent as ReactKeyboardEvent, type ReactNode, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useCore } from '~/app/useCore';
import { useI18n } from '~/i18n';
import {
  activeTabAtom,
  confirmAtom,
  coreStatusAtom,
  dismissToast,
  geodataDownloadAtom,
  profilesAtom,
  toastsAtom,
} from '~/store/app';
import type { GeodataDownload } from '~/types/ipc';
import { formatBytes } from '~/utils/format';

const layers: Array<() => void> = [];
if (typeof window !== 'undefined') {
  window.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') layers[layers.length - 1]?.();
  });
}

export function useLayer(onClose: () => void) {
  const close = useRef(onClose);
  close.current = onClose;
  useLayoutEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    const run = () => close.current();
    layers.push(run);
    return () => {
      layers.splice(layers.indexOf(run), 1);
      before?.focus({ preventScroll: true });
    };
  }, []);
}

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
  const id = useId();
  return (
    <div className="seg" role="radiogroup" aria-label={label}>
      {options.map((o) => (
        <button key={o.value} type="button" role="radio" aria-checked={o.value === value} onClick={() => onChange(o.value)}>
          {o.value === value && <motion.i layoutId={id} className="seg-thumb" />}
          <span>{o.label}</span>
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
  const id = useId();
  return (
    <div className="tabs" role="tablist">
      {options.map((o) => (
        <button key={o.value} type="button" role="tab" aria-selected={o.value === value} onClick={() => onChange(o.value)}>
          {o.label}
          {o.value === value && <motion.i layoutId={id} className="tab-line" />}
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
  const { t } = useI18n();
  const { busy, start } = useCore();
  return (
    <Page title={title} fill>
      <Empty title={t('The core is not running')} hint={t('Start it to see this page.')}>
        <Button kind="primary" disabled={busy} onClick={() => void start()}>
          {t('Start')}
        </Button>
      </Empty>
    </Page>
  );
}

export function Spinner() {
  return (
    <svg className="spinner" viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="12" cy="12" r="9" />
    </svg>
  );
}

export function Chip({ on, children, onClick }: { on: boolean; children: ReactNode; onClick: () => void }) {
  return (
    <button type="button" className="chip" aria-pressed={on} onClick={onClick}>
      {on && <Check size={14} />}
      {children}
    </button>
  );
}

export function Select<T extends string>({
  value,
  label,
  options,
  disabled,
  className = '',
  children,
  onChange,
}: {
  value: T;
  label: string;
  options: Option<T>[];
  disabled?: boolean;
  className?: string;
  children?: ReactNode;
  onChange: (next: T) => void;
}) {
  const [menu, setMenu] = useState<MenuState | null>(null);
  return (
    <>
      <button
        type="button"
        className={`select ${className}`}
        aria-label={label}
        aria-haspopup="menu"
        aria-expanded={menu !== null}
        disabled={disabled}
        onClick={(e) => {
          const box = e.currentTarget.getBoundingClientRect();
          setMenu({
            x: box.left,
            y: box.bottom + 4,
            width: box.width,
            items: options.map((o) => ({ label: o.label, checked: o.value === value, run: () => o.value !== value && onChange(o.value) })),
          });
        }}
      >
        {children ?? <span className="clip">{options.find((o) => o.value === value)?.label ?? value}</span>}
        <ChevronDown size={16} />
      </button>
      <Menu menu={menu} onClose={() => setMenu(null)} />
    </>
  );
}

export function SettingRow({ label, hint, children }: { label: string; hint?: ReactNode; children: ReactNode }) {
  return (
    <div className="setting">
      <span>
        {label}
        {hint && <small>{hint}</small>}
      </span>
      <span className="row setting-value">
        {children}
      </span>
    </div>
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
  const { t } = useI18n();
  const box = useRef<HTMLDivElement>(null);
  useLayer(onClose);
  useEffect(() => {
    const target = box.current?.querySelector<HTMLElement>('.modal-body input, .modal-body textarea, footer .primary');
    (target ?? box.current)?.focus();
  }, []);
  return createPortal(
    <motion.div className="backdrop" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0, pointerEvents: 'none' }} transition={{ duration: 0.18 }}>
      <motion.div
        ref={box}
        tabIndex={-1}
        className={`modal ${wide ? 'wide' : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label={title}
        initial={{ y: 32, scale: 0.94 }}
        animate={{ y: 0, scale: 1 }}
        exit={{ y: 12, scale: 0.97, transition: { duration: 0.15 } }}
      >
        <header>
          <h2 className="clip">{title}</h2>
          <Button kind="quiet" small icon={t('Close')} onClick={onClose}>
            <X size={16} />
          </Button>
        </header>
        <div className="modal-body">{children}</div>
        {footer && <footer>{footer}</footer>}
      </motion.div>
    </motion.div>,
    document.body,
  );
}

export function ConfirmHost() {
  const { t } = useI18n();
  const [request, setRequest] = useAtom(confirmAtom);
  const close = () => setRequest(null);
  return (
    <AnimatePresence>
      {request && (
        <Modal
          title={request.title}
          onClose={close}
          footer={
            <>
              <Button kind="quiet" onClick={close}>
                {t('Cancel')}
              </Button>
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
      )}
    </AnimatePresence>
  );
}

export type MenuItem = { label: ReactNode; checked?: boolean; danger?: boolean; run: () => unknown };
export type MenuState = { x: number; y: number; width?: number; items: MenuItem[] };

function MenuBox({ menu, onClose }: { menu: MenuState; onClose: () => void }) {
  const box = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState({ left: menu.x, top: menu.y });
  useLayer(onClose);
  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    setPos({
      left: Math.max(8, Math.min(menu.x, window.innerWidth - el.offsetWidth - 8)),
      top: Math.max(8, Math.min(menu.y, window.innerHeight - el.offsetHeight - 8)),
    });
    (el.querySelector<HTMLElement>('[aria-checked="true"]') ?? el.querySelector('button'))?.focus();
  }, [menu]);
  const move = (e: ReactKeyboardEvent) => {
    const step = { ArrowDown: 1, ArrowUp: -1 }[e.key];
    if (!step || !box.current) return;
    e.preventDefault();
    const list = [...box.current.querySelectorAll('button')];
    list[(list.indexOf(document.activeElement as HTMLButtonElement) + step + list.length) % list.length]?.focus();
  };
  const picking = menu.items.some((item) => item.checked !== undefined);
  return (
    <div onClick={(e) => e.stopPropagation()}>
      <div className="shade" onClick={onClose} />
      <motion.div
        ref={box}
        className="menu"
        role="menu"
        style={{ ...pos, minWidth: menu.width, transformOrigin: 'top' }}
        initial={{ opacity: 0, scaleY: 0.7, y: -6 }}
        animate={{ opacity: 1, scaleY: 1, y: 0 }}
        exit={{ opacity: 0, pointerEvents: 'none', transition: { duration: 0.1 } }}
        transition={{ type: 'spring', bounce: 0.1, visualDuration: 0.2 }}
        onKeyDown={move}
      >
        {menu.items.map((item, i) => (
          <button
            key={i}
            type="button"
            role={picking ? 'menuitemradio' : 'menuitem'}
            aria-checked={picking ? Boolean(item.checked) : undefined}
            className={item.danger ? 'danger' : ''}
            onClick={() => {
              onClose();
              void item.run();
            }}
          >
            <span className="clip grow">{item.label}</span>
            {item.checked && <Check size={16} />}
          </button>
        ))}
      </motion.div>
    </div>
  );
}

export function Menu({ menu, onClose }: { menu: MenuState | null; onClose: () => void }) {
  return createPortal(<AnimatePresence>{menu && <MenuBox menu={menu} onClose={onClose} />}</AnimatePresence>, document.body);
}

export function GeodataProgressView({
  geodata,
  className = 'toast-download',
}: {
  geodata: GeodataDownload;
  className?: string;
}) {
  const { t } = useI18n();
  const percent =
    geodata.total > 0 ? Math.min(100, Math.round((geodata.received / geodata.total) * 100)) : null;
  return (
    <div className={className}>
      <div className="geodata-progress-head">
        <span>{t('Downloading rule database {0}', geodata.name)}</span>
        {percent !== null && <span className="num">{percent}%</span>}
      </div>
      <div
        className="progress"
        role="progressbar"
        aria-label={geodata.name}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percent ?? undefined}
      >
        <i style={percent !== null ? { width: `${percent}%` } : undefined} />
      </div>
      <small>
        {geodata.received > 0
          ? formatBytes(geodata.received) + (geodata.total > 0 ? ` / ${formatBytes(geodata.total)}` : '')
          : t('Connecting…')}
      </small>
    </div>
  );
}

export function ToastHost() {
  const { t } = useI18n();
  const toasts = useAtomValue(toastsAtom);
  const geodata = useAtomValue(geodataDownloadAtom);
  const tab = useAtomValue(activeTabAtom);
  const coreState = useAtomValue(coreStatusAtom).state;
  const profiles = useAtomValue(profilesAtom);
  const inlineOnHome =
    tab === 'overview' && coreState !== 'running' && coreState !== 'error' && (profiles?.length ?? 0) > 0;
  const showGeodataToast = Boolean(geodata && !inlineOnHome);
  return (
    <div className="toasts" aria-live="polite">
      <AnimatePresence mode="popLayout">
        {showGeodataToast && geodata && (
          <motion.div
            key="geodata"
            layout
            className="toast info"
            initial={{ opacity: 0, y: 40, scale: 0.92 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, scale: 0.94, transition: { duration: 0.15 } }}
          >
            <Download size={17} />
            <GeodataProgressView geodata={geodata} />
          </motion.div>
        )}
        {toasts.map((toast) => (
          <motion.div
            key={toast.id}
            layout
            className={`toast ${toast.tone}`}
            initial={{ opacity: 0, y: 40, scale: 0.92 }}
            animate={{ opacity: 1, y: 0, scale: 1 }}
            exit={{ opacity: 0, scale: 0.94, transition: { duration: 0.15 } }}
          >
            {toast.tone === 'success' ? <Check size={17} /> : toast.tone === 'error' ? <CircleAlert size={17} /> : <Info size={17} />}
            <span>{toast.message}</span>
            {toast.link && (
              <button type="button" className="toast-link" onClick={() => void toast.link?.open()}>
                {toast.link.label}
              </button>
            )}
            <button type="button" aria-label={t('Close')} onClick={() => dismissToast(toast.id)}>
              <X size={16} />
            </button>
          </motion.div>
        ))}
      </AnimatePresence>
    </div>
  );
}
