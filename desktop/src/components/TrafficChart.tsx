import { useAtomValue } from 'jotai';
import { useState } from 'react';
import { TRAFFIC_SAMPLES } from '~/app/AppShell';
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
  const { tr } = useI18n();
  const samples = useAtomValue(trafficHistoryAtom);
  const [hover, setHover] = useState<number | null>(null);
  const max = niceMax(Math.max(10240, ...samples.map((s) => Math.max(s.up, s.down))));
  const last = TRAFFIC_SAMPLES - 1;
  const offset = TRAFFIC_SAMPLES - samples.length;
  const curve = (key: 'up' | 'down') => {
    const y = samples.map((s) => 100 - (s[key] / max) * 94);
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
  const down = curve('down');
  const at = hover === null ? undefined : samples[hover - offset];
  const line = { fill: 'none', strokeWidth: 2, strokeLinejoin: 'round', vectorEffect: 'non-scaling-stroke' } as const;

  return (
    <div
      className="chart"
      role="img"
      aria-label={tr('最近 90 秒的网速', 'Speed over the last 90 seconds')}
      onMouseMove={(e) => {
        const box = e.currentTarget.getBoundingClientRect();
        setHover(Math.round(((e.clientX - box.left) / box.width) * last));
      }}
      onMouseLeave={() => setHover(null)}
    >
      {[1, 0.5].map((part) => (
        <div key={part} className="chart-line num" style={{ top: `${100 - part * 94}%` }}>
          {formatSpeed(max * part)}
        </div>
      ))}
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
            <path d={curve('up')} stroke="var(--upload)" {...line} />
          </>
        )}
      </svg>
      {at && hover !== null && (
        <>
          <div className="chart-cursor" style={{ left: `${(hover / last) * 100}%` }} />
          <div
            className="chart-tip num"
            style={hover > last / 2 ? { right: `calc(${100 - (hover / last) * 100}% + 10px)` } : { left: `calc(${(hover / last) * 100}% + 10px)` }}
          >
            <span className="muted">{tr(`${last - hover} 秒前`, `${last - hover} s ago`)}</span>
            <br />↓ {formatSpeed(at.down)}
            <br />↑ {formatSpeed(at.up)}
          </div>
        </>
      )}
    </div>
  );
}
