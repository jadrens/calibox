import { useAtom, useAtomValue } from 'jotai';
import { Check, ChevronDown, CircleAlert, Download, Info, type LucideIcon, Search, X } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { type ButtonHTMLAttributes, Fragment, type KeyboardEvent as ReactKeyboardEvent, type CSSProperties, type ReactNode, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { BASE, FAST, LEAVE, SETTLE, useTiming } from '~/app/motion';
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
  /** What it started is still running. An icon makes way for the spinner. */
  busy?: boolean;
};

export function Button({ kind, small, icon, busy, disabled, className = '', children, ...rest }: ButtonProps) {
  const names = ['btn', kind, small && 'small', icon && 'icon', busy && 'busy', className].filter(Boolean).join(' ');
  return (
    <button type="button" className={names} title={icon} aria-label={icon} aria-busy={busy || undefined} disabled={disabled || busy} {...rest}>
      {busy && <Spinner />}
      {!(busy && icon) && children}
    </button>
  );
}

/** Replaces a short text or icon by the next one. `id` tells them apart. */
export function Swap({ id, className = '', children }: { id: string; className?: string; children: ReactNode }) {
  return (
    <span className={`swap ${className}`}>
      <AnimatePresence mode="popLayout" initial={false}>
        <motion.span
          key={id}
          className="clip"
          initial={{ opacity: 0, y: 8 }}
          animate={{ opacity: 1, y: 0 }}
          exit={{ opacity: 0, y: -8, transition: useTiming({ duration: FAST }) }}
          transition={useTiming({ duration: BASE })}
        >
          {children}
        </motion.span>
      </AnimatePresence>
    </span>
  );
}

/** Tab keeps to the dialog. A dialog opened from it has its own. */
export function keepFocus(e: ReactKeyboardEvent<HTMLElement>) {
  const box = e.currentTarget;
  if (e.key !== 'Tab' || !box.contains(e.target as Node)) return;
  const list = [...box.querySelectorAll<HTMLElement>('button, input, textarea, select, a[href], [tabindex="0"]')].filter(
    (el) => !el.matches(':disabled, [tabindex="-1"]') && el.offsetParent !== null,
  );
  const [first, last] = [list[0], list[list.length - 1]];
  const at = document.activeElement;
  if (!first) e.preventDefault();
  else if (e.shiftKey ? at === first || at === box : at === last) {
    e.preventDefault();
    (e.shiftKey ? last : first).focus();
  }
}

/** Arrow keys choose among options that are one stop for Tab. */
function chooseByArrow(e: ReactKeyboardEvent<HTMLElement>) {
  const step = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }[e.key];
  if (!step) return;
  e.preventDefault();
  const list = [...e.currentTarget.querySelectorAll('button')];
  const next = list[(list.indexOf(document.activeElement as HTMLButtonElement) + step + list.length) % list.length];
  next?.focus();
  next?.click();
}

const tabStop = <T extends string>(options: Option<T>[], value: T, i: number) =>
  options[i].value === value || (i === 0 && options.every((o) => o.value !== value)) ? 0 : -1;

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

export type Option<T extends string> = { value: T; label: ReactNode; icon?: LucideIcon };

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
    <div className="seg" role="radiogroup" aria-label={label} onKeyDown={chooseByArrow}>
      {options.map((o, i) => (
        <button key={o.value} type="button" role="radio" tabIndex={tabStop(options, value, i)} aria-checked={o.value === value} onClick={() => onChange(o.value)}>
          {o.value === value && <motion.i layoutId={id} className="seg-thumb" />}
          <span className={o.icon ? 'with-icon' : undefined}>
            {o.icon && <o.icon size={15} aria-hidden="true" />}
            {o.label}
          </span>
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
    <div className="tabs" role="tablist" onKeyDown={chooseByArrow}>
      {options.map((o, i) => (
        <button key={o.value} type="button" role="tab" tabIndex={tabStop(options, value, i)} aria-selected={o.value === value} onClick={() => onChange(o.value)}>
          {o.icon && <o.icon size={16} aria-hidden="true" />}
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

/** The content of a tab. It comes from the side on which its tab is. */
export function TabPanel({ index, className = '', children }: { index: number; className?: string; children: ReactNode }) {
  const from = useRef(index);
  const side = useRef(0);
  if (from.current !== index) {
    side.current = Math.sign(index - from.current);
    from.current = index;
  }
  return (
    <div key={index} role="tabpanel" className={`panel-in ${className}`} style={{ '--from': `${side.current * 24}px` } as CSSProperties}>
      {children}
    </div>
  );
}

/** Stands for content that is on its way. It stays hidden for a moment, as most answers are quick. */
export function Loading({ rows = 4, tall }: { rows?: number; tall?: boolean }) {
  const { t } = useI18n();
  return (
    <div className={`loading ${tall ? 'tall' : ''}`} role="status" aria-label={t('Loading')}>
      {Array.from({ length: rows }, (_, i) => (
        <i key={i} />
      ))}
    </div>
  );
}

export function LoadFailed({ error, onRetry }: { error: string; onRetry: () => unknown }) {
  const { t } = useI18n();
  const [busy, setBusy] = useState(false);
  const retry = async () => {
    setBusy(true);
    await onRetry();
    setBusy(false);
  };
  return (
    <div className="empty" role="alert">
      <CircleAlert size={28} className="danger" />
      <b>{t('Could not load')}</b>
      <span className="selectable">{error}</span>
      <Button busy={busy} onClick={() => void retry()}>
        {t('Retry')}
      </Button>
    </div>
  );
}

export function CoreStopped({ title }: { title: string }) {
  const { t } = useI18n();
  const { busy, start } = useCore();
  return (
    <Page title={title} fill>
      <Empty title={t('The core is not running')} hint={t('Start it to see this page.')}>
        <Button kind="primary" busy={busy} onClick={() => void start()}>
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
            items: options.map((o) => ({ label: o.label, icon: o.icon, checked: o.value === value, run: () => o.value !== value && onChange(o.value) })),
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
    <motion.div className="backdrop" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0, pointerEvents: 'none' }} transition={useTiming({ duration: BASE })}>
      <motion.div
        ref={box}
        tabIndex={-1}
        className={`modal ${wide ? 'wide' : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label={title}
        onKeyDown={keepFocus}
        initial={{ y: 32, scale: 0.94 }}
        animate={{ y: 0, scale: 1 }}
        exit={{ y: 12, scale: 0.97, transition: LEAVE }}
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

export type MenuItem = { label: ReactNode; icon?: LucideIcon; checked?: boolean; danger?: boolean; /** Starts a new section. */ apart?: boolean; run: () => unknown };
export type MenuState = { x: number; y: number; width?: number; title?: string; items: MenuItem[] };

type PopupProps = {
  at: { x: number; y: number; width?: number };
  /** A menu is one stop for Tab. A dialog has more to reach than its options. */
  role: 'menu' | 'dialog';
  label?: string;
  className?: string;
  onClose: () => void;
  children: ReactNode;
};

/** A box next to what opened it. Arrow keys move between its options. */
export function Popup({ at, role, label, className = '', onClose, children }: PopupProps) {
  const box = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState({ left: at.x, top: at.y });
  useLayer(onClose);
  useLayoutEffect(() => {
    const el = box.current;
    if (!el) return;
    setPos({
      left: Math.max(8, Math.min(at.x, window.innerWidth - el.offsetWidth - 8)),
      top: Math.max(8, Math.min(at.y, window.innerHeight - el.offsetHeight - 8)),
    });
    // No choice is marked before the user moves. The arrow keys start from here.
    el.focus();
  }, [at]);
  const move = (e: ReactKeyboardEvent<HTMLElement>) => {
    if (e.key === 'Tab') {
      if (role === 'dialog') return keepFocus(e);
      e.preventDefault();
      return onClose();
    }
    const way = { ArrowDown: 1, ArrowUp: -1, ArrowRight: 1, ArrowLeft: -1 }[e.key];
    if (!way || !box.current) return;
    const list = [...box.current.querySelectorAll<HTMLElement>('[role^="menuitem"], [role="radio"]')];
    const line = (el: HTMLElement) => el.getBoundingClientRect().top;
    const columns = list.filter((el) => line(el) === line(list[0])).length;
    const sideways = e.key === 'ArrowLeft' || e.key === 'ArrowRight';
    if (sideways && columns < 2) return;
    e.preventDefault();
    const row = document.activeElement?.closest('.relay');
    const from = list.findIndex((el) => el === document.activeElement || (row && el.closest('.relay') === row));
    if (from < 0) return (list.find((el) => el.ariaChecked === 'true') ?? list.at(way > 0 ? 0 : -1))?.focus();
    const to = list[from + way * (sideways ? 1 : columns)];
    (to ?? (columns < 2 ? list.at(way > 0 ? 0 : -1) : undefined))?.focus();
  };
  return (
    <div onClick={(e) => e.stopPropagation()}>
      <div
        className="shade"
        onClick={onClose}
        onContextMenu={(e) => {
          e.preventDefault();
          onClose();
        }}
      />
      <motion.div
        ref={box}
        className={`menu ${className}`}
        role={role}
        tabIndex={-1}
        aria-label={label}
        style={{ ...pos, minWidth: at.width, transformOrigin: 'top' }}
        initial={{ opacity: 0, scaleY: 0.7, y: -6 }}
        animate={{ opacity: 1, scaleY: 1, y: 0 }}
        exit={{ opacity: 0, pointerEvents: 'none', transition: { duration: FAST } }}
        transition={useTiming({ ...SETTLE, visualDuration: BASE })}
        onKeyDown={move}
      >
        {children}
      </motion.div>
    </div>
  );
}

function MenuBox({ menu, onClose }: { menu: MenuState; onClose: () => void }) {
  const picking = menu.items.some((item) => item.checked !== undefined);
  return (
    <Popup at={menu} role="menu" label={menu.title} onClose={onClose}>
      {menu.title && <small className="menu-title clip">{menu.title}</small>}
      {menu.items.map((item, i) => (
        <Fragment key={i}>
          {item.apart && <hr />}
          <button
            type="button"
            role={picking ? 'menuitemradio' : 'menuitem'}
            aria-checked={picking ? Boolean(item.checked) : undefined}
            className={item.danger ? 'danger' : ''}
            onClick={() => {
              onClose();
              void item.run();
            }}
          >
            {item.icon && <item.icon size={16} aria-hidden="true" />}
            <span className="clip grow">{item.label}</span>
            {item.checked && <Check size={15} className="menu-check" />}
          </button>
        </Fragment>
      ))}
    </Popup>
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
        <i style={percent !== null ? { transform: `scaleX(${percent / 100})` } : undefined} />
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
            exit={{ opacity: 0, scale: 0.94, transition: LEAVE }}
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
            exit={{ opacity: 0, scale: 0.94, transition: LEAVE }}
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
