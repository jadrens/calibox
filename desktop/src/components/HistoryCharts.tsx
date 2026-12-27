import { Fragment, type KeyboardEvent, type MouseEvent, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useI18n } from '~/i18n';
import type { HistoryPoint, HistoryStep } from '~/types/calibox';
import { formatBytes } from '~/utils/format';
import {
  addDays,
  calendarDays,
  dateOf,
  formatDay,
  formatSlot,
  formatWeekday,
  heatLevel,
  hourOf,
  maxPointsValue,
  niceMax,
  totalOf,
} from '~/utils/history';

const HOURS = Array.from({ length: 24 }, (_, i) => i);
const LEVELS = [1, 2, 3, 4, 5];
const two = (n: number) => String(n).padStart(2, '0');

type Tip = { x: number; y: number; title: string; point?: HistoryPoint };
function useTip() {
  const { t } = useI18n();
  const ref = useRef<HTMLDivElement>(null);
  const [tip, setTip] = useState<Tip | null>(null);
  const show = (target: Element, title: string, point?: HistoryPoint) => {
    const box = ref.current?.getBoundingClientRect();
    if (!box) return;
    const r = target.getBoundingClientRect();
    setTip({ x: r.left - box.left + r.width / 2, y: r.top - box.top, title, point });
  };
  const width = ref.current?.clientWidth ?? 0;
  const node = tip ? (
    <div
      className="hist-tip"
      style={{ left: Math.min(Math.max(tip.x, 80), Math.max(80, width - 80)), top: tip.y }}
      role="status"
    >
      <strong>{tip.title}</strong>
      <span>
        <i className="dot down" /> {t('Download')} <b>{formatBytes(tip.point?.download ?? 0)}</b>
      </span>
      <span>
        <i className="dot up" /> {t('Upload')} <b>{formatBytes(tip.point?.upload ?? 0)}</b>
      </span>
      <span>
        {t('Connections')} <b>{tip.point?.connections ?? 0}</b>
      </span>
    </div>
  ) : null;
  return { ref, setTip, show, hide: () => setTip(null), node };
}

function Legend({ tile }: { tile?: boolean }) {
  const { t } = useI18n();
  return (
    <div className="hist-scale" aria-hidden>
      <span>{t('Low')}</span>
      {[0, ...LEVELS].map((level) => (
        <i key={level} className={tile ? 'heat tile' : 'heat'} data-level={level} />
      ))}
      <span>{t('High')}</span>
    </div>
  );
}

export function CalendarView({
  month,
  points,
  today,
  selected,
  onSelect,
}: {
  month: string;
  points: HistoryPoint[];
  today: string;
  selected?: string;
  onSelect: (date: string) => void;
}) {
  const { lang } = useI18n();
  const tip = useTip();
  const { byDay, max } = useMemo(
    () => ({
      byDay: new Map(points.map((p) => [dateOf(p.start), p])),
      max: maxPointsValue(points, totalOf),
    }),
    [points],
  );
  const days = useMemo(() => calendarDays(month), [month]);
  return (
    <div className="hist-chart" ref={tip.ref} onMouseLeave={tip.hide}>
      <div className="hist-calendar">
        {days.slice(0, 7).map((day) => (
          <span key={day} className="weekday">
            {formatWeekday(day, lang)}
          </span>
        ))}
        {days.map((day) => {
          if (!day.startsWith(month)) return <span key={day} />;
          const point = byDay.get(day);
          const total = totalOf(point);
          const dayLabel = formatDay(day, lang, true);
          const hover = (e: { currentTarget: Element }) =>
            tip.show(e.currentTarget, dayLabel, point);
          return (
            <button
              key={day}
              type="button"
              className={`heat tile day ${day === today ? 'today' : ''} ${day === selected ? 'selected' : ''}`}
              data-level={heatLevel(total, max)}
              disabled={day > today}
              aria-pressed={day === selected}
              aria-label={`${dayLabel}: ${formatBytes(total)}`}
              onClick={() => onSelect(day)}
              onMouseEnter={hover}
              onFocus={hover}
              onBlur={tip.hide}
            >
              <b>{Number(day.slice(8))}</b>
              <small>{total > 0 ? formatBytes(total) : ''}</small>
            </button>
          );
        })}
      </div>
      <Legend tile />
      {tip.node}
    </div>
  );
}

export function HoursView({
  from,
  to,
  points,
  selected,
  onSelect,
}: {
  from: string;
  to: string;
  points: HistoryPoint[];
  selected?: string;
  onSelect: (point: HistoryPoint) => void;
}) {
  const { lang } = useI18n();
  const tip = useTip();
  const { cells, max } = useMemo(() => {
    const map = new Map<string, HistoryPoint>();
    for (const p of points) map.set(p.start.slice(0, 13), p);
    return { cells: map, max: maxPointsValue(points, totalOf) };
  }, [points]);
  const days = useMemo(() => {
    const out: string[] = [];
    for (let day = from; day <= to; day = addDays(day, 1)) out.push(day);
    return out;
  }, [from, to]);
  const every = days.length > 31 ? 7 : days.length > 14 ? 2 : 1;
  return (
    <div className="hist-chart" ref={tip.ref} onMouseLeave={tip.hide}>
      <div className={`hist-hours ${days.length > 31 ? 'dense' : ''}`}>
        <span />
        {HOURS.map((h) => (
          <span key={h} className="hour-label">
            {h % 3 === 0 ? two(h) : ''}
          </span>
        ))}
        {days.map((day, i) => {
          const fullDay = formatDay(day, lang, true);
          return (
            <Fragment key={day}>
              <span className="row-label">
                {(days.length - 1 - i) % every === 0 ? formatDay(day, lang) : ''}
              </span>
              {HOURS.map((h) => {
                const id = `${day}T${two(h)}`;
                const point = cells.get(id);
                const title = `${fullDay} ${two(h)}:00`;
                if (!point) {
                  return (
                    <span
                      key={h}
                      className="heat"
                      data-level={0}
                      onMouseEnter={(e) => tip.show(e.currentTarget, title)}
                    />
                  );
                }
                return (
                  <button
                    key={h}
                    type="button"
                    className={`heat ${selected === point.start ? 'selected' : ''}`}
                    data-level={heatLevel(totalOf(point), max)}
                    aria-label={`${title}: ${formatBytes(totalOf(point))}`}
                    onClick={() => onSelect(point)}
                    onMouseEnter={(e) => tip.show(e.currentTarget, title, point)}
                    onFocus={(e) => tip.show(e.currentTarget, title, point)}
                    onBlur={tip.hide}
                  />
                );
              })}
            </Fragment>
          );
        })}
      </div>
      <Legend />
      {tip.node}
    </div>
  );
}
export function DayBars({ date, points }: { date: string; points: HistoryPoint[] }) {
  const { lang } = useI18n();
  const tip = useTip();
  const byHour = useMemo(() => new Map(points.map((p) => [hourOf(p.start), p])), [points]);
  const max = useMemo(() => niceMax(maxPointsValue(points, totalOf)), [points]);
  const dayLabel = formatDay(date, lang);
  return (
    <div className="hist-chart" ref={tip.ref} onMouseLeave={tip.hide}>
      <div className="hist-bars">
        {HOURS.map((h) => {
          const point = byHour.get(h);
          const height = (n: number) => `${(n / max) * 100}%`;
          return (
            <div
              key={h}
              className="slot"
              onMouseEnter={(e) =>
                tip.show(e.currentTarget, `${dayLabel} ${two(h)}:00`, point)
              }
            >
              <div className="bar">
                {point ? (
                  <>
                    <i className="up" style={{ height: height(point.upload) }} />
                    <i className="down" style={{ height: height(point.download) }} />
                  </>
                ) : null}
              </div>
              <span className="hour-label">{h % 3 === 0 ? two(h) : ''}</span>
            </div>
          );
        })}
        <span className="max">{formatBytes(max)}</span>
      </div>
      {tip.node}
    </div>
  );
}

const HEIGHT = 240;
const PAD = { top: 12, right: 12, bottom: 26, left: 64 };

export function LineView({
  points,
  step,
  onSelect,
}: {
  points: HistoryPoint[];
  step: HistoryStep;
  onSelect: (point: HistoryPoint) => void;
}) {
  const { lang, t } = useI18n();
  const tip = useTip();
  const [width, setWidth] = useState(800);
  const [hover, setHover] = useState<number | null>(null);
  useLayoutEffect(() => {
    const el = tip.ref.current;
    if (!el) return;
    const observer = new ResizeObserver(() => setWidth(el.clientWidth));
    observer.observe(el);
    return () => observer.disconnect();
  }, [tip.ref]);

  const plotW = Math.max(10, width - PAD.left - PAD.right);
  const plotH = HEIGHT - PAD.top - PAD.bottom;
  const { max, downPath, upPath, ticks } = useMemo(() => {
    const m = niceMax(maxPointsValue(points, (p) => Math.max(p.download, p.upload)));
    const calcX = (i: number) =>
      PAD.left + (points.length > 1 ? (i / (points.length - 1)) * plotW : plotW / 2);
    const calcY = (v: number) => PAD.top + plotH - (v / m) * plotH;
    const buildPath = (key: 'download' | 'upload') =>
      points.length > 1
        ? points.map((p, i) => `${i ? 'L' : 'M'}${calcX(i).toFixed(1)},${calcY(p[key]).toFixed(1)}`).join('')
        : '';
    const labels = Math.max(2, Math.min(points.length, Math.floor(plotW / 110)));
    const tickIndices =
      points.length > 0
        ? [
            ...new Set(
              Array.from({ length: labels }, (_, i) =>
                Math.round((i * (points.length - 1)) / Math.max(1, labels - 1)),
              ),
            ),
          ]
        : [];
    return {
      max: m,
      downPath: buildPath('download'),
      upPath: buildPath('upload'),
      ticks: tickIndices,
    };
  }, [points, plotW, plotH]);
  const x = (i: number) =>
    PAD.left + (points.length > 1 ? (i / (points.length - 1)) * plotW : plotW / 2);
  const y = (v: number) => PAD.top + plotH - (v / max) * plotH;

  const point = (i: number) => {
    if (!points[i]) return;
    setHover(i);
    tip.setTip({
      x: x(i) + (x(i) > width / 2 ? -90 : 90),
      y: 130,
      title: formatSlot(points[i].start, step, lang),
      point: points[i],
    });
  };
  const move = (e: MouseEvent) => {
    if (points.length === 0) return;
    const box = e.currentTarget.getBoundingClientRect();
    const ratio = (e.clientX - box.left - PAD.left) / plotW;
    const nextIdx = Math.min(points.length - 1, Math.max(0, Math.round(ratio * (points.length - 1))));
    if (nextIdx !== hover) point(nextIdx);
  };
  const onKeyDown = (e: KeyboardEvent) => {
    if (points.length === 0) return;
    const by = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    if (by) {
      const nextIdx = Math.min(points.length - 1, Math.max(0, (hover ?? points.length - 1) + by));
      if (nextIdx !== hover) point(nextIdx);
    } else if (e.key === 'Enter' && hover !== null && points[hover]) onSelect(points[hover]);
    else return;
    e.preventDefault();
  };
  const leave = () => {
    setHover(null);
    tip.hide();
  };

  return (
    <div className="hist-chart" ref={tip.ref}>
      <div className="legend">
        <span>
          <i className="dot down" /> {t('Download')}
        </span>
        <span>
          <i className="dot up" /> {t('Upload')}
        </span>
      </div>
      <div
        className="hist-line"
        role="slider"
        tabIndex={0}
        aria-label={t('Traffic history')}
        aria-valuemin={0}
        aria-valuemax={points.length - 1}
        aria-valuenow={hover ?? points.length - 1}
        aria-valuetext={
          hover !== null && points[hover]
            ? `${formatSlot(points[hover].start, step, lang)}: ↓ ${formatBytes(points[hover].download)}, ↑ ${formatBytes(points[hover].upload)}`
            : undefined
        }
        onMouseMove={move}
        onMouseLeave={leave}
        onBlur={leave}
        onKeyDown={onKeyDown}
        onClick={() => hover !== null && points[hover] && onSelect(points[hover])}
      >
        <svg width={width} height={HEIGHT} aria-hidden>
          {[0, 0.25, 0.5, 0.75, 1].map((f) => (
            <g key={f}>
              <line
                className="grid"
                x1={PAD.left}
                x2={width - PAD.right}
                y1={y(f * max)}
                y2={y(f * max)}
              />
              <text x={PAD.left - 8} y={y(f * max) + 4} textAnchor="end">
                {formatBytes(f * max)}
              </text>
            </g>
          ))}
          {ticks.map((i, n) => (
            <text
              key={i}
              x={x(i)}
              y={HEIGHT - 6}
              textAnchor={n === 0 ? 'start' : n === ticks.length - 1 ? 'end' : 'middle'}
            >
              {step === '1d'
                ? formatDay(dateOf(points[i].start), lang)
                : formatSlot(points[i].start, step, lang)}
            </text>
          ))}
          {points.length > 1 ? (
            <>
              <path className="path down" d={downPath} />
              <path className="path up" d={upPath} />
            </>
          ) : null}
          {hover !== null && points[hover] ? (
            <>
              <line
                className="cross"
                x1={x(hover)}
                x2={x(hover)}
                y1={PAD.top}
                y2={PAD.top + plotH}
              />
              <circle className="mark down" cx={x(hover)} cy={y(points[hover].download)} r={4} />
              <circle className="mark up" cx={x(hover)} cy={y(points[hover].upload)} r={4} />
            </>
          ) : null}
        </svg>
      </div>
      {tip.node}
    </div>
  );
}
