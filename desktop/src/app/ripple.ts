const TARGETS = '.btn, .chip, .select, .tile, .power-button, .app-nav-item, .card-hit, .quick, .seg button, .tabs button, .menu button';

export function installRipple(): void {
  document.addEventListener('pointerdown', (e) => {
    const target = e.button === 0 && e.target instanceof Element ? e.target.closest<HTMLButtonElement>(TARGETS) : null;
    if (!target || target.disabled || window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const box = target.getBoundingClientRect();
    const x = e.clientX - box.left;
    const y = e.clientY - box.top;
    const radius = Math.hypot(Math.max(x, box.width - x), Math.max(y, box.height - y));
    const holder = document.createElement('span');
    holder.className = 'ripple';
    const wave = document.createElement('i');
    wave.style.cssText = `left:${x - radius}px;top:${y - radius}px;width:${radius * 2}px;height:${radius * 2}px`;
    holder.append(wave);
    target.append(holder);
    wave.addEventListener('animationend', () => holder.remove());
  });
}
