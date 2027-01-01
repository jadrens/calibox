/** The web view would offer Back and Reload. Only text that can be edited or copied keeps its menu. */
export function keepsNativeMenu(target: EventTarget | null, selected: string): boolean {
  const el = target as Element | null;
  return selected !== '' || Boolean(el?.closest?.('input, textarea, [contenteditable="true"]'));
}

export function hideNativeMenu() {
  window.addEventListener('contextmenu', (e) => {
    if (!keepsNativeMenu(e.target, window.getSelection()?.toString() ?? '')) e.preventDefault();
  });
}
