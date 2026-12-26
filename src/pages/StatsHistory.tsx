import { useAtomValue } from 'jotai';
import { CalendarDays, ChartLine, ChevronLeft, ChevronRight, Grid3x3, Table2, X } from 'lucide-react';
import { type ReactNode, useCallback, useEffect, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useRefresh } from '~/app/useCore';
import { useSettings } from '~/app/useSettings';
import { CalendarView, DayBars, HoursView, LineView } from '~/components/HistoryCharts';
import { Button, Empty, Segmented, Select, SettingRow, Switch, Tabs } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { HistoryPoint, HistoryQuery, HistoryResponse, HistoryStep, StatsKind, StatsScope } from '~/types/calibox';
import { formatBytes } from '~/utils/format';
import { addDays, addMonths, autoStep, coreTime, dateOf, daysBetween, fillPoints, formatDay, formatSlot, lastDayOf, offsetMs, STEP_MS, totalOf } from '~/utils/history';
import { useKindOptions } from './Stats';

type View = 'calendar' | 'hours' | 'line' | 'table';
type Preset = '1' | '7' | '30' | '90' | '365' | 'custom';
type Selection = { from: string; to: string; label: string; start: string; date: string };

const TABLE_ROWS = 200;

function useHistory(query: HistoryQuery | null) {
  const api = useAtomValue(apiConfigAtom);
  const id = query && JSON.stringify([api.baseURL, query]);
  const latest = useRef(id);
  latest.current = id;
  const [state, setState] = useState<{ id: string; data?: HistoryResponse | null; error?: string } | null>(null);
  const load = useCallback(async () => {
    if (!id) return;
    const [, wanted] = JSON.parse(id) as [string, HistoryQuery];
    const next = await caliboxApi.getStatsHistory(api, wanted).then(
      (data) => ({ id, data }),
      (err: unknown) => ({ id, error: err instanceof Error ? err.message : String(err) }),
    );
    if (latest.current === id) setState(next);
  }, [api, id]);
  useEffect(() => {
    void load();
    const timer = window.setInterval(() => void load(), 10_000);
    return () => window.clearInterval(timer);
  }, [load]);
  useRefresh(load);
  const current = state?.id === id ? state : null;
  return { data: current?.data, error: current?.error, load };
}

export function StatsHistory({ scope, startedAt, search }: { scope: StatsScope; startedAt?: string; search: string }) {
  const { tr, isZh } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { update } = useSettings();
  const kinds = useKindOptions();
  const today = dateOf(coreTime(Date.now(), offsetMs(startedAt ?? '')));
  const [view, setView] = useState<View>('calendar');
  const [month, setMonth] = useState(today.slice(0, 7));
  const [preset, setPreset] = useState<Preset>('7');
  const [custom, setCustom] = useState({ from: addDays(today, -6), to: today });
  const [stepChoice, setStepChoice] = useState<HistoryStep | 'auto'>('auto');
  const [selection, setSelection] = useState<Selection | null>(null);
  const [kind, setKind] = useState<StatsKind>('outbounds');
  const [entry, setEntry] = useState<{ by: StatsKind; key: string } | null>(null);

  const range =
    view === 'calendar' ? { from: `${month}-01`, to: lastDayOf(month) } : preset === 'custom' ? custom : { from: addDays(today, 1 - Number(preset)), to: today };
  const days = daysBetween(range.from, range.to) + 1;
  const step: HistoryStep = view === 'calendar' ? '1d' : view === 'hours' ? '1h' : stepChoice === 'auto' ? autoStep(days) : stepChoice;
  const tooFine = days * (STEP_MS['1d'] / STEP_MS[step]) > 10_000;
  const valid = days > 0 && days <= 3660 && !tooFine && (view !== 'hours' || days <= 366);
  const day = view === 'calendar' ? selection?.date : undefined;

  const main = useHistory(valid ? { step, ...range, scope, ...entry } : null);
  const hours = useHistory(day ? { step: '1h', from: day, to: day, scope, ...entry } : null);
  const slot = selection ? { from: selection.from, to: selection.to } : range;
  const ranking = useHistory(valid ? { step, ...slot, scope, by: kind, limit: 1000 } : null);
  const { data } = main;

  useEffect(() => setSelection(null), [view, month, preset, custom, stepChoice, scope]);

  const record = async (on: boolean) => {
    const done = await attempt(async () => {
      await caliboxApi.patchConfigs(api, { stats: on ? { persist: true, history: true } : { history: false } });
      return true;
    });
    if (!done) return;
    await update({ trafficHistory: on });
    await Promise.all([main.load(), ranking.load()]);
  };

  if (data === null) {
    return <Empty title={tr('这个内核不支持流量历史', 'This core has no traffic history')} hint={tr('请更新内核或使用自带的内核。', 'Update the core or use the bundled one.')} />;
  }
  if (data && !data.enabled && !data.first) {
    return (
      <Empty
        title={tr('还没有记录流量历史', 'Traffic history is off')}
        hint={tr(
          '开启后会按 5 分钟、小时和天记录流量，保存在这台电脑上。其中包括访问过的域名和时间。以前的流量无法补录。',
          'When on, traffic is recorded by 5 minutes, hour and day and saved on this computer. This includes which domains were visited and when. Past traffic cannot be added.',
        )}
      >
        <Button kind="primary" onClick={() => void record(true)}>
          {tr('开始记录', 'Start recording')}
        </Button>
      </Empty>
    );
  }

  const pick = (p: HistoryPoint) => {
    if (selection?.start === p.start) return setSelection(null);
    const date = dateOf(p.start);
    const label = formatSlot(p.start, step, isZh);
    if (step === '1d') return setSelection({ from: date, to: date, label, start: p.start, date });
    const iso = p.start.length > 16 ? p.start : `${p.start}:00${data?.from.slice(19) ?? 'Z'}`;
    const from = Date.parse(iso) / 1000;
    setSelection({ from: String(from), to: String(from + STEP_MS[step] / 1000), label, start: p.start, date });
  };

  const points = data?.points ?? [];
  const none = <p className="muted">{tr('这段时间没有流量记录。', 'No traffic was recorded in this range.')}</p>;
  let body: ReactNode;
  if (!valid) body = <p className="muted">{tr('时间范围太长，请选粗一点的粒度。', 'That range is too long for this resolution.')}</p>;
  else if (!data) body = <p className="muted">{main.error ?? tr('读取中', 'Loading')}</p>;
  else if (view === 'calendar') {
    body = (
      <>
        <CalendarView
          month={month}
          points={points}
          today={today}
          selected={day}
          onSelect={(date) => pick({ start: `${date}T00:00:00`, upload: 0, download: 0, connections: 0 })}
        />
        {day && (
          <div className="hist-day">
            <h3>{formatDay(day, isZh, true)}</h3>
            {hours.data?.points.length ? (
              <DayBars date={day} points={hours.data.points} />
            ) : (
              hours.data &&
              (points.some((p) => dateOf(p.start) === day) ? <p className="muted">{tr('这一天的小时明细已经过期。', 'The hours of this day are no longer stored.')}</p> : none)
            )}
          </div>
        )}
      </>
    );
  } else if (points.length === 0) body = none;
  else if (view === 'hours') body = <HoursView {...range} points={points} selected={selection?.start} onSelect={pick} />;
  else if (view === 'line') body = <LineView points={fillPoints(data, Date.now())} step={data.step} onSelect={pick} />;
  else {
    const rows = [...points].reverse();
    const top = Math.max(1, ...points.map(totalOf));
    body = (
      <div className="hist-table">
        <table className="table num">
          <thead>
            <tr>
              <th>{tr('时间', 'Time')}</th>
              <th style={{ width: '32%' }}>{tr('总量', 'Total')}</th>
              <th className="right">{tr('下载', 'Down')}</th>
              <th className="right">{tr('上传', 'Up')}</th>
              <th className="right">{tr('连接', 'Conns')}</th>
            </tr>
          </thead>
          <tbody>
            {rows.slice(0, TABLE_ROWS).map((p) => (
              <tr key={p.start} className={`clickable ${selection?.start === p.start ? 'selected' : ''}`} onClick={() => pick(p)}>
                <td>
                  <button type="button">{formatSlot(p.start, data.step, isZh)}</button>
                </td>
                <td>
                  <small>{formatBytes(totalOf(p))}</small>
                  <div className="bar">
                    <i style={{ width: `${(totalOf(p) / top) * 100}%` }} />
                  </div>
                </td>
                <td className="right">{formatBytes(p.download)}</td>
                <td className="right">{formatBytes(p.upload)}</td>
                <td className="right muted">{p.connections}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {rows.length > TABLE_ROWS && (
          <p className="muted">{tr(`只显示最近 ${TABLE_ROWS} 行，共 ${rows.length} 行。`, `Showing the latest ${TABLE_ROWS} of ${rows.length} rows.`)}</p>
        )}
      </div>
    );
  }

  const q = search.trim().toLowerCase();
  const all = ranking.data?.keys ?? [];
  const keys = all.filter((k) => !q || k.key.toLowerCase().includes(q)).slice(0, 200);
  const top = Math.max(1, ...all.map(totalOf));
  const stepName = { '5m': tr('5 分钟', '5 minutes'), '1h': tr('1 小时', '1 hour'), '1d': tr('1 天', '1 day') };
  const monthLabel = new Intl.DateTimeFormat(isZh ? 'zh-CN' : 'en', { year: 'numeric', month: 'long', timeZone: 'UTC' }).format(new Date(`${month}-01T00:00:00Z`));
  const viewLabel = (icon: ReactNode, text: string) => (
    <span className="hist-view">
      {icon}
      {text}
    </span>
  );

  return (
    <div className="hist">
      <section className="card">
        <div className="hist-tools">
          <Segmented<View>
            label={tr('显示方式', 'View')}
            value={view}
            onChange={setView}
            options={[
              { value: 'calendar', label: viewLabel(<CalendarDays size={15} />, tr('日历', 'Calendar')) },
              { value: 'hours', label: viewLabel(<Grid3x3 size={15} />, tr('小时', 'Hours')) },
              { value: 'line', label: viewLabel(<ChartLine size={15} />, tr('折线', 'Line')) },
              { value: 'table', label: viewLabel(<Table2 size={15} />, tr('表格', 'Table')) },
            ]}
          />
          <div className="grow" />
          {view === 'calendar' ? (
            <>
              <Button kind="quiet" icon={tr('上个月', 'Previous month')} onClick={() => setMonth((m) => addMonths(m, -1))}>
                <ChevronLeft size={18} />
              </Button>
              <b className="hist-month">{monthLabel}</b>
              <Button kind="quiet" icon={tr('下个月', 'Next month')} disabled={month >= today.slice(0, 7)} onClick={() => setMonth((m) => addMonths(m, 1))}>
                <ChevronRight size={18} />
              </Button>
            </>
          ) : (
            <>
              {preset === 'custom' && (
                <>
                  <input
                    type="date"
                    className="input"
                    aria-label={tr('从', 'From')}
                    value={custom.from}
                    max={custom.to}
                    onChange={(e) => e.target.value && setCustom({ ...custom, from: e.target.value })}
                  />
                  <input
                    type="date"
                    className="input"
                    aria-label={tr('到', 'To')}
                    value={custom.to}
                    min={custom.from}
                    max={today}
                    onChange={(e) => e.target.value && setCustom({ ...custom, to: e.target.value })}
                  />
                </>
              )}
              <Select<Preset>
                label={tr('时间范围', 'Range')}
                value={preset}
                onChange={setPreset}
                options={[
                  ...(view === 'hours' ? [] : [{ value: '1' as const, label: tr('今天', 'Today') }]),
                  { value: '7', label: tr('7 天', '7 days') },
                  { value: '30', label: tr('30 天', '30 days') },
                  { value: '90', label: tr('90 天', '90 days') },
                  { value: '365', label: tr('1 年', '1 year') },
                  { value: 'custom', label: tr('自定义', 'Custom') },
                ]}
              />
              {view !== 'hours' && (
                <Select<HistoryStep | 'auto'>
                  label={tr('粒度', 'Resolution')}
                  value={stepChoice}
                  onChange={setStepChoice}
                  options={[
                    { value: 'auto', label: `${tr('自动', 'Auto')} (${stepName[autoStep(days)]})` },
                    { value: '5m', label: stepName['5m'] },
                    { value: '1h', label: stepName['1h'] },
                    { value: '1d', label: stepName['1d'] },
                  ]}
                />
              )}
            </>
          )}
        </div>
        <div className="hist-sum num">
          <span className="muted">{data && `${formatBytes(totalOf(data))} · ↓ ${formatBytes(data.download)} · ↑ ${formatBytes(data.upload)}`}</span>
          {entry && (
            <button type="button" className="chip" aria-pressed title={tr('显示全部流量', 'Show all traffic')} onClick={() => setEntry(null)}>
              <span className="clip">{entry.key}</span>
              <X size={14} />
            </button>
          )}
        </div>
        {body}
      </section>

      <section className="card">
        <div className="hist-sum">
          <h2>{selection ? selection.label : tr('整段时间', 'Whole range')}</h2>
          {selection && (
            <Button small onClick={() => setSelection(null)}>
              {tr('取消选择', 'Clear selection')}
            </Button>
          )}
        </div>
        <Tabs value={kind} onChange={setKind} options={kinds} />
        {keys.length === 0 ? (
          <p className="muted">{ranking.error ?? (ranking.data ? tr('没有记录。', 'Nothing recorded.') : tr('读取中', 'Loading'))}</p>
        ) : (
          <table className="table num">
            <thead>
              <tr>
                <th>{tr('名称', 'Name')}</th>
                <th style={{ width: '24%' }}>{tr('占比', 'Share')}</th>
                <th className="right" style={{ width: 92 }}>
                  {tr('下载', 'Down')}
                </th>
                <th className="right" style={{ width: 92 }}>
                  {tr('上传', 'Up')}
                </th>
                <th className="right" style={{ width: 84 }}>
                  {tr('连接', 'Conns')}
                </th>
              </tr>
            </thead>
            <tbody>
              {keys.map((k) => {
                const on = entry?.by === kind && entry.key === k.key;
                const toggle = () => setEntry(on ? null : { by: kind, key: k.key });
                return (
                  <tr key={k.key} className={`clickable ${on ? 'selected' : ''}`} onClick={toggle}>
                    <td title={k.key}>
                      <button type="button" title={tr('只看它的历史', 'Show only its history')}>
                        {k.key}
                      </button>
                    </td>
                    <td>
                      <div className="bar">
                        <i style={{ width: `${(totalOf(k) / top) * 100}%` }} />
                      </div>
                    </td>
                    <td className="right">{formatBytes(k.download)}</td>
                    <td className="right">{formatBytes(k.upload)}</td>
                    <td className="right muted">{k.connections}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </section>

      {data && (
        <section className="card">
          <SettingRow
            label={tr('记录流量历史', 'Record traffic history')}
            hint={
              data.enabled
                ? data.persist
                  ? tr('保存在这台电脑上。', 'Saved on this computer.')
                  : tr('只在内存里，内核停止后丢失。', 'In memory only, lost when the core stops.')
                : tr('已关闭，上面是以前的数据。', 'Off. The data above is older.')
            }
          >
            <Button
              kind="danger"
              small
              onClick={() =>
                askConfirm({
                  title: tr('删除流量历史？', 'Delete the traffic history?'),
                  body: tr('所有时间的历史都会删除，累计统计会保留。', 'The history of all dates is deleted. The totals stay.'),
                  action: tr('删除', 'Delete'),
                  run: async () => {
                    await attempt(() => caliboxApi.clearStatsHistory(api), tr('已删除', 'Deleted'));
                    setSelection(null);
                    await Promise.all([main.load(), ranking.load()]);
                  },
                })
              }
            >
              {tr('删除历史', 'Delete history')}
            </Button>
            <Switch checked={data.enabled} label={tr('记录流量历史', 'Record traffic history')} onChange={(on) => void record(on)} />
          </SettingRow>
        </section>
      )}
    </div>
  );
}
