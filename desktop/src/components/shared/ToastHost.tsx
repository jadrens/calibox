import { useAtomValue } from 'jotai';
import { AlertCircle, CheckCircle2, Info, X } from 'lucide-react';
import { dismissToast, toastsAtom } from '~/store/app';

export function ToastHost() {
  const toasts = useAtomValue(toastsAtom);
  if (toasts.length === 0) return null;

  return (
    <div className="m-toast-host" aria-live="polite">
      {toasts.map((toast) => {
        const icon =
          toast.kind === 'success' ? (
            <CheckCircle2 size={16} color="var(--success)" />
          ) : toast.kind === 'error' ? (
            <AlertCircle size={16} color="var(--danger)" />
          ) : (
            <Info size={16} color="var(--accent)" />
          );
        const cls =
          toast.kind === 'success'
            ? 'm-toast m-toast-success'
            : toast.kind === 'error'
              ? 'm-toast m-toast-error'
              : 'm-toast';
        return (
          <div key={toast.id} className={cls}>
            {icon}
            <span style={{ flex: 1 }}>{toast.message}</span>
            <button
              type="button"
              onClick={() => dismissToast(toast.id)}
              aria-label="Dismiss"
              style={{
                border: 'none',
                background: 'transparent',
                cursor: 'pointer',
                padding: 2,
                display: 'grid',
                placeItems: 'center',
                color: 'var(--text-muted)',
              }}
            >
              <X size={14} />
            </button>
          </div>
        );
      })}
    </div>
  );
}
