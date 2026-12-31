import { useAtomValue } from 'jotai';
import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { TRAFFIC_SAMPLES } from '~/app/AppShell';
import { motionReduced } from '~/app/motion';
import { useI18n } from '~/i18n';
import { trafficHistoryAtom } from '~/store/app';
import { formatSpeed } from '~/utils/format';

function niceMax(value: number): number {
  let unit = 1024;
  while (value > unit * 1000) unit *= 1024;
  const step = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000].find((n) => n * unit >= value) ?? 1000;
  return step * unit;
}

export function TrafficChart() {
  const { t } = useI18n();
  const samples = useAtomValue(trafficHistoryAtom);
  const [hover, setHover] = useState<number | null>(null);
  const plot = useRef<HTMLDivElement>(null);
  const last = TRAFFIC_SAMPLES - 1;
  // The curve moves on by one sample instead of jumping. Only the layer moves, nothing is drawn again.
  useLayoutEffect(() => {
    const el = plot.current;
    if (!el || samples.length < 2 || motionReduced()) return;
    const move = el.animate([{ transform: `translateX(${100 / last}%)` }, { transform: 'none' }], { duration: 600, easing: 'cubic-bezier(0.2, 0, 0, 1)' });
    return () => move.cancel();
  }, [samples, last]);
  const offset = TRAFFIC_SAMPLES - samples.length;
  const { max, down, up } = useMemo(() => {
    let peak = 10240;
    for (let i = 0; i < samples.length; i++) {
      const s = samples[i];
      if (s.up > peak) peak = s.up;
      if (s.down > peak) peak = s.down;
    }
    const top = niceMax(peak);
    const buildCurve = (key: 'up' | 'down') => {
      const y = samples.map((s) => 100 - (s[key] / top) * 94);
      const slope = (i: number) => {
        const before = y[i] - y[i - 1];
        const after = y[i + 1] - y[i];
        return before * after > 0 ? (2 * before * after) / (before + after) : 0;
      };
      return y.reduce((path, value, i) => {
        const x = offset + i;
        if (i === 0) return `M${x},${value.toFixed(2)}`;
        const from = (y[i - 1] + slope(i - 1) / 3).toFixed(2);
        const to = (value - slope(i) / 3).toFixed(2);
        return `${path} C${(x - 2 / 3).toFixed(2)},${from} ${(x - 1 / 3).toFixed(2)},${to} ${x},${value.toFixed(2)}`;
      }, '');
    };
    return {
      max: top,
      down: samples.length > 1 ? buildCurve('down') : '',
      up: samples.length > 1 ? buildCurve('up') : '',
    };
  }, [samples, offset]);
  const at = hover === null ? undefined : samples[hover - offset];
  const line = { fill: 'none', strokeWidth: 2, strokeLinejoin: 'round', vectorEffect: 'non-scaling-stroke' } as const;

  return (
    <div
      className="chart"
      role="img"
      aria-label={t('Speed over the last 90 seconds')}
      onMouseMove={(e) => {
        const box = e.currentTarget.getBoundingClientRect();
        const next = Math.round(((e.clientX - box.left) / box.width) * last);
        setHover((prev) => (prev === next ? prev : next));
      }}
      onMouseLeave={() => setHover(null)}
    >
      {[1, 0.5].map((part) => (
        <div key={part} className="chart-line num" style={{ top: `${100 - part * 94}%` }}>
          {formatSpeed(max * part)}
        </div>
      ))}
      <div className="chart-plot">
      <div ref={plot} className="chart-layer">
      <svg viewBox={`0 0 ${last} 100`} preserveAspectRatio="none" aria-hidden="true">
        {samples.length > 1 && (
          <>
            <defs>
              <linearGradient id="fill" x1="0" y1="0" x2="0" y2="1">
                <stop offset="0" stopColor="var(--download)" stopOpacity={0.32} />
                <stop offset="1" stopColor="var(--download)" stopOpacity={0} />
              </linearGradient>
            </defs>
            <path d={`${down} L${last},100 L${offset},100 Z`} fill="url(#fill)" />
            <path d={down} stroke="var(--download)" {...line} />
            <path d={up} stroke="var(--upload)" {...line} />
          </>
        )}
      </svg>
      </div>
      </div>
      {at && hover !== null && (
        <>
          <div className="chart-cursor" style={{ left: `${(hover / last) * 100}%` }} />
          <div
            className="chart-tip num"
            style={hover > last / 2 ? { right: `calc(${100 - (hover / last) * 100}% + 10px)` } : { left: `calc(${(hover / last) * 100}% + 10px)` }}
          >
            <span className="muted">{t('{0} s ago', last - hover)}</span>
            <br />↓ {formatSpeed(at.down)}
            <br />↑ {formatSpeed(at.up)}
          </div>
        </>
      )}
    </div>
  );
}
