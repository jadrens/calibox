import type { KeyboardEvent } from 'react';

/** Enter and Space do on a table row what a click does. A control inside of it keeps its own keys. */
export const onRowKey = (action: () => void) => (e: KeyboardEvent) => {
  if (e.target !== e.currentTarget || (e.key !== 'Enter' && e.key !== ' ')) return;
  e.preventDefault();
  action();
};
