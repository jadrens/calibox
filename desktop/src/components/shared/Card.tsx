import type { ReactNode } from 'react';

interface CardProps {
  title?: string;
  subtitle?: string;
  icon?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
}

export function Card({ title, subtitle, icon, actions, children, className = '' }: CardProps) {
  return (
    <section className={`m-card ${className}`}>
      {(title || actions) && (
        <header className="m-card-header">
          <div className="m-card-title-wrap">
            {icon && <div className="m-card-icon">{icon}</div>}
            <div>
              {title && <h2 className="m-card-title">{title}</h2>}
              {subtitle && <p className="m-card-sub">{subtitle}</p>}
            </div>
          </div>
          {actions && <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>{actions}</div>}
        </header>
      )}
      {children}
    </section>
  );
}
