import type { ReactNode } from 'react';

type BadgeTone = 'neutral' | 'accent' | 'success' | 'warning' | 'danger';

interface BadgeProps {
  tone?: BadgeTone;
  children: ReactNode;
  title?: string;
}

export function Badge({ tone = 'neutral', children, title }: BadgeProps) {
  const toneClass = tone === 'neutral' ? '' : `m-badge-${tone}`;
  return (
    <span className={`m-badge ${toneClass}`.trim()} title={title}>
      {children}
    </span>
  );
}
