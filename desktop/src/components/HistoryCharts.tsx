import {
  Fragment,
  type KeyboardEvent,
  memo,
  type MouseEvent,
  type RefObject,
  useCallback,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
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
import {
  clampTipX,
  createHoverIndexController,
  createTipController,
  type HoverIndexController,
  type TipController,
} from '~/utils/historyTip';

const HOURS = Array.from({ length: 24 }, (_, i) => i);
const LEVELS = [1, 2, 3, 4, 5];
const two = (n: number) => String(n).padStart(2, '0');

const ChartTooltip = memo(function ChartTooltip({
  containerRef,
  controller,
}: {
  containerRef: RefObject<HTMLDivElement | null>;
  controller: TipController;
}) {
  const { t } = useI18n();
  const tip = useSyncExternalStore(controller.subscribe, controller.getSnapshot, controller.getSnapshot);
  if (!tip) return null;
  const width = containerRef.current?.clientWidth ?? 0;
  return (
    <div
      className="hist-tip"
      style={{ left: clampTipX(tip.x, width), top: tip.y }}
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
  );
});

function useTipController() {
  const ref = useRef<HTMLDivElement>(null);
  const controller = useMemo(() => createTipController(), []);
  const show = useCallback(
    (target: Element, title: string, point?: HistoryPoint) => {
      const box = ref.current?.getBoundingClientRect();
      if (!box) return;
      const r = target.getBoundingClientRect();
      controller.set({ x: r.left - box.left + r.width / 2, y: r.top - box.top, title, point });
    },
    [controller],
  );
  const hide = useCallback(() => controller.hide(), [controller]);
  return { ref, controller, show, hide };
}

const Legend = memo(function Legend({ tile }: { tile?: boolean }) {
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
});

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
  const tip = useTipController();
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
      <ChartTooltip containerRef={tip.ref} controller={tip.controller} />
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
  const tip = useTipController();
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
      <ChartTooltip containerRef={tip.ref} controller={tip.controller} />
    </div>
  );
}
export function DayBars({ date, points }: { date: string; points: HistoryPoint[] }) {
  const { lang } = useI18n();
  const tip = useTipController();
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
      <ChartTooltip containerRef={tip.ref} controller={tip.controller} />
    </div>
  );
}

const HEIGHT = 240;
const PAD = { top: 12, right: 12, bottom: 26, left: 64 };

const LineStaticLayers = memo(function LineStaticLayers({
  width,
  plotW,
  plotH,
  max,
  downPath,
  upPath,
  ticks,
  points,
  step,
  lang,
}: {
  width: number;
  plotW: number;
  plotH: number;
  max: number;
  downPath: string;
  upPath: string;
  ticks: number[];
  points: HistoryPoint[];
  step: HistoryStep;
  lang: string;
}) {
  const x = (i: number) =>
    PAD.left + (points.length > 1 ? (i / (points.length - 1)) * plotW : plotW / 2);
  const y = (v: number) => PAD.top + plotH - (v / max) * plotH;
  return (
    <>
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
    </>
  );
});

const LineCrosshair = memo(function LineCrosshair({
  controller,
  points,
  plotW,
  plotH,
  max,
}: {
  controller: HoverIndexController;
  points: HistoryPoint[];
  plotW: number;
  plotH: number;
  max: number;
}) {
  const hover = useSyncExternalStore(controller.subscribe, controller.getSnapshot, controller.getSnapshot);
  if (hover === null || !points[hover]) return null;
  const cx = PAD.left + (points.length > 1 ? (hover / (points.length - 1)) * plotW : plotW / 2);
  const y = (v: number) => PAD.top + plotH - (v / max) * plotH;
  return (
    <>
      <line
        className="cross"
        x1={cx}
        x2={cx}
        y1={PAD.top}
        y2={PAD.top + plotH}
      />
      <circle className="mark down" cx={cx} cy={y(points[hover].download)} r={4} />
      <circle className="mark up" cx={cx} cy={y(points[hover].upload)} r={4} />
    </>
  );
});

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
  const tip = useTipController();
  const hoverController = useMemo(() => createHoverIndexController(), []);
  const sliderRef = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(800);
  useLayoutEffect(() => {
    const el = tip.ref.current;
    if (!el) return;
    const observer = new ResizeObserver(() => {
      const next = el.clientWidth;
      setWidth((prev) => (prev === next ? prev : next));
    });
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

  const syncAria = (idx: number | null) => {
    const el = sliderRef.current;
    if (!el) return;
    el.setAttribute('aria-valuenow', String(idx ?? points.length - 1));
    if (idx !== null && points[idx]) {
      const p = points[idx];
      el.setAttribute(
        'aria-valuetext',
        `${formatSlot(p.start, step, lang)}: ↓ ${formatBytes(p.download)}, ↑ ${formatBytes(p.upload)}`,
      );
    } else {
      el.removeAttribute('aria-valuetext');
    }
  };

  const point = (i: number) => {
    if (!points[i]) return;
    hoverController.set(i);
    syncAria(i);
    tip.controller.set({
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
    if (nextIdx !== hoverController.getSnapshot()) point(nextIdx);
  };
  const onKeyDown = (e: KeyboardEvent) => {
    if (points.length === 0) return;
    const hover = hoverController.getSnapshot();
    const by = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    if (by) {
      const nextIdx = Math.min(points.length - 1, Math.max(0, (hover ?? points.length - 1) + by));
      if (nextIdx !== hover) point(nextIdx);
    } else if (e.key === 'Enter' && hover !== null && points[hover]) onSelect(points[hover]);
    else return;
    e.preventDefault();
  };
  const leave = () => {
    hoverController.set(null);
    syncAria(null);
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
        ref={sliderRef}
        className="hist-line"
        role="slider"
        tabIndex={0}
        aria-label={t('Traffic history')}
        aria-valuemin={0}
        aria-valuemax={points.length - 1}
        aria-valuenow={points.length - 1}
        onMouseMove={move}
        onMouseLeave={leave}
        onBlur={leave}
        onKeyDown={onKeyDown}
        onClick={() => {
          const hover = hoverController.getSnapshot();
          if (hover !== null && points[hover]) onSelect(points[hover]);
        }}
      >
        <svg width={width} height={HEIGHT} aria-hidden>
          <LineStaticLayers
            width={width}
            plotW={plotW}
            plotH={plotH}
            max={max}
            downPath={downPath}
            upPath={upPath}
            ticks={ticks}
            points={points}
            step={step}
            lang={lang}
          />
          <LineCrosshair
            controller={hoverController}
            points={points}
            plotW={plotW}
            plotH={plotH}
            max={max}
          />
        </svg>
      </div>
      <ChartTooltip containerRef={tip.ref} controller={tip.controller} />
    </div>
  );
}
