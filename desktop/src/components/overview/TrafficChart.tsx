import type { TrafficSample } from '~/modules/overview/hooks';

interface TrafficChartProps {
  samples: TrafficSample[];
}

interface SparklineChartProps {
  values: number[];
  colorVar: string;
  gradientId: string;
  height?: number;
  minScale?: number;
}

function buildSmoothPath(points: Array<{ x: number; y: number }>): string {
  if (points.length === 0) return '';
  if (points.length === 1) return `M ${points[0].x} ${points[0].y}`;
  let d = `M ${points[0].x.toFixed(1)} ${points[0].y.toFixed(1)}`;
  for (let i = 0; i < points.length - 1; i++) {
    const p0 = points[i];
    const p1 = points[i + 1];
    const cx = ((p0.x + p1.x) / 2).toFixed(1);
    d += ` C ${cx} ${p0.y.toFixed(1)}, ${cx} ${p1.y.toFixed(1)}, ${p1.x.toFixed(1)} ${p1.y.toFixed(1)}`;
  }
  return d;
}

export function SparklineChart({
  values,
  colorVar,
  gradientId,
  height = 76,
  minScale = 8 * 1024,
}: SparklineChartProps) {
  const width = 320;
  const padTop = 8;
  const usableHeight = Math.max(12, height - padTop);
  const series = values.length >= 2 ? values : values.length === 1 ? [0, values[0]] : [0, 0];
  const maxVal = Math.max(minScale, ...series);

  const points = series.map((val, idx) => {
    const x = (idx / (series.length - 1)) * width;
    const ratio = Math.min(1, Math.max(0, val / maxVal));
    const y = padTop + usableHeight * (1 - ratio);
    return { x, y };
  });

  const linePath = buildSmoothPath(points);
  const areaPath =
    points.length >= 2
      ? `${linePath} L ${points[points.length - 1].x.toFixed(1)} ${height} L ${points[0].x.toFixed(1)} ${height} Z`
      : '';

  return (
    <svg
      viewBox={`0 0 ${width} ${height}`}
      preserveAspectRatio="none"
      style={{ width: '100%', height: '100%', display: 'block' }}
      aria-hidden="true"
    >
      <defs>
        <linearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stopColor={colorVar} stopOpacity="0.26" />
          <stop offset="100%" stopColor={colorVar} stopOpacity="0" />
        </linearGradient>
      </defs>
      {areaPath && <path d={areaPath} fill={`url(#${gradientId})`} />}
      {linePath && (
        <path
          d={linePath}
          fill="none"
          stroke={colorVar}
          strokeWidth="2.2"
          strokeLinecap="round"
        />
      )}
    </svg>
  );
}

export function TrafficChart({ samples }: TrafficChartProps) {
  const width = 560;
  const height = 132;
  const padTop = 10;
  const padBottom = 6;
  const usableHeight = height - padTop - padBottom;

  const maxVal = Math.max(1024, ...samples.map((s) => Math.max(s.down, s.up)));

  const count = Math.max(samples.length, 2);
  const toPoints = (pick: (s: TrafficSample) => number) =>
    samples.map((s, idx) => {
      const x = (idx / (count - 1)) * width;
      const ratio = Math.min(1, Math.max(0, pick(s) / maxVal));
      const y = padTop + usableHeight * (1 - ratio);
      return { x, y };
    });

  const downPoints = toPoints((s) => s.down);
  const upPoints = toPoints((s) => s.up);
  const downLine = buildSmoothPath(downPoints);
  const upLine = buildSmoothPath(upPoints);
  const downArea =
    downPoints.length >= 2
      ? `${downLine} L ${downPoints[downPoints.length - 1].x.toFixed(1)} ${height} L ${downPoints[0].x.toFixed(1)} ${height} Z`
      : '';

  return (
    <div style={{ width: '100%', height: 132, overflow: 'hidden', borderRadius: 12 }}>
      <svg
        viewBox={`0 0 ${width} ${height}`}
        preserveAspectRatio="none"
        style={{ width: '100%', height: '100%', display: 'block' }}
        aria-label="Traffic chart"
      >
        <defs>
          <linearGradient id="downAreaGrad" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="var(--download)" stopOpacity="0.28" />
            <stop offset="100%" stopColor="var(--download)" stopOpacity="0.02" />
          </linearGradient>
        </defs>

        <line
          x1="0"
          y1={height * 0.33}
          x2={width}
          y2={height * 0.33}
          stroke="var(--border)"
          strokeDasharray="3 4"
        />
        <line
          x1="0"
          y1={height * 0.66}
          x2={width}
          y2={height * 0.66}
          stroke="var(--border)"
          strokeDasharray="3 4"
        />

        {downArea && <path d={downArea} fill="url(#downAreaGrad)" />}
        {upLine && (
          <path
            d={upLine}
            fill="none"
            stroke="var(--upload)"
            strokeWidth="2"
            strokeLinecap="round"
            opacity="0.85"
          />
        )}
        {downLine && (
          <path
            d={downLine}
            fill="none"
            stroke="var(--download)"
            strokeWidth="2.4"
            strokeLinecap="round"
          />
        )}
      </svg>
    </div>
  );
}
