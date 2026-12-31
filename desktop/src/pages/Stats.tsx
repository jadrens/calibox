import { useAtomValue } from 'jotai';
import { lazy, Suspense, useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore, useDocumentVisible, useRefresh } from '~/app/useCore';
import { Button, CoreStopped, Empty, Loading, Page, SearchBox, Segmented, Tabs } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { StatsBucket, StatsKind, StatsResponse, StatsScope, UserAccountStats } from '~/types/calibox';
import { formatBytes, quotaBarColor } from '~/utils/format';

let statsHistoryPromise: Promise<{ default: typeof import('./StatsHistory').StatsHistory }> | null = null;

export function preloadStatsHistory() {
  statsHistoryPromise ??= import('./StatsHistory').then((m) => ({ default: m.StatsHistory }));
  return statsHistoryPromise;
}

const LazyStatsHistory = lazy(preloadStatsHistory);

export function useKindOptions(): { value: StatsKind; label: string }[] {
  const { t } = useI18n();
  return [
    { value: 'outbounds', label: t('Nodes') },
    { value: 'apps', label: t('Apps') },
    { value: 'domains', label: t('Domains') },
    { value: 'inbounds', label: t('Inbounds') },
    { value: 'users', label: t('Users') },
  ];
}

export function StatsPage() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
  const visible = useDocumentVisible();
  const [stats, setStats] = useState<StatsResponse | null>(null);
  const [users, setUsers] = useState<Record<string, UserAccountStats>>({});
  const [kind, setKind] = useState<StatsKind>('outbounds');
  const [mode, setMode] = useState<'totals' | 'history'>('totals');
  const [scope, setScope] = useState<StatsScope>('all');
  const kinds = useKindOptions();
  const [search, setSearch] = useState('');

  const load = useCallback(async () => {
    if (!running) return;
    const [s, u] = await Promise.all([
      caliboxApi.getStats(api, scope).catch(() => null),
      caliboxApi.getUsers(api).catch(() => ({ users: {} })),
    ]);
    if (s) setStats(s);
    setUsers(u.users ?? {});
  }, [api, running, scope]);
  useEffect(() => {
    if (!running) return;
    void preloadStatsHistory();
  }, [running]);
  useEffect(() => {
    if (!running || !visible) return;
    void load();
    if (mode !== 'totals') return;
    const timer = window.setInterval(() => void load(), 4000);
    return () => window.clearInterval(timer);
  }, [load, mode, running, visible]);
  useRefresh(load);

  const rows = useMemo<StatsBucket[]>(() => {
    const q = search.trim().toLowerCase();
    let list = [...(stats?.[kind] ?? [])];
    if (kind === 'users') {
      const known = new Set(list.map((r) => r.key));
      for (const u of Object.values(users)) {
        if (!known.has(u.name)) list.push({ key: u.name, upload: u.upload, download: u.download, connections: u.active, active: u.active });
      }
    }
    if (q) list = list.filter((r) => r.key.toLowerCase().includes(q));
    return list.sort((a, b) => b.upload + b.download - a.upload - a.download).slice(0, 200);
  }, [stats, users, kind, search]);
  const top = rows.reduce((best, r) => Math.max(best, r.upload + r.download), 1);

  const title = t('Statistics');
  if (!running) return <CoreStopped title={title} />;

  return (
    <Page
      fill
      title={title}
      tools={
        <>
          {stats && mode === 'totals' && (
            <span className="muted num wide-only">
              ↓ {formatBytes(stats.downloadTotal)} · ↑ {formatBytes(stats.uploadTotal)}
            </span>
          )}
          <SearchBox value={search} placeholder={t('Search')} onChange={setSearch} />
          {mode === 'totals' && (
            <Button
              onClick={() =>
                askConfirm({
                  title: t('Reset statistics?'),
                  body: t('Totals of closed connections are cleared. User quotas stay.'),
                  action: t('Reset'),
                  run: async () => {
                    await attempt(() => caliboxApi.resetStats(api));
                    await load();
                  },
                })
              }
            >
              {t('Reset')}
            </Button>
          )}
        </>
      }
    >
      <div className="stats-modes">
        <Segmented
          label={t('Statistics view')}
          value={mode}
          onChange={setMode}
          options={[
            { value: 'totals', label: t('Totals') },
            { value: 'history', label: t('History') },
          ]}
        />
        <div className="grow" />
        {stats?.config.persist ? (
          <Segmented<StatsScope>
            label={t('Data range')}
            value={scope}
            onChange={setScope}
            options={[
              { value: 'all', label: t('Saved') },
              { value: 'runtime', label: t('This run') },
            ]}
          />
        ) : (
          stats && <span className="muted">{t('This run only')}</span>
        )}
      </div>
      {mode === 'history' ? (
        <Suspense fallback={<Loading rows={6} tall />}>
          <LazyStatsHistory scope={scope} startedAt={stats?.startedAt} search={search} />
        </Suspense>
      ) : (
        <>
          <Tabs value={kind} onChange={setKind} options={kinds} />
          {!stats ? (
            <Loading rows={8} />
          ) : rows.length === 0 ? (
            <Empty
              title={t('No data yet')}
              hint={kind === 'apps' && !stats?.config.apps ? t('Per-app statistics are off in the profile.') : undefined}
            />
          ) : (
            <div className="scroll">
              <table className="table num">
                <thead>
                  <tr>
                    <th>{t('Name')}</th>
                    <th style={{ width: '24%' }}>{kind === 'users' ? t('Quota') : t('Share')}</th>
                    <th className="right" style={{ width: 92 }}>
                      {t('Down')}
                    </th>
                    <th className="right" style={{ width: 92 }}>
                      {t('Up')}
                    </th>
                    <th className="right" style={{ width: 118 }}>
                      {t('Open / total')}
                    </th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((r) => {
                    const total = r.upload + r.download;
                    const user = kind === 'users' ? users[r.key] : undefined;
                    const used = user ? user.upload + user.download : total;
                    const percent = user?.limit ? Math.min(100, (used / user.limit) * 100) : (total / top) * 100;
                    return (
                      <tr key={r.key}>
                        <td title={r.key}>{r.key}</td>
                        <td>
                          {kind === 'users' && (
                            <small>
                              {formatBytes(used)} / {user?.limit ? formatBytes(user.limit) : t('unlimited')}
                            </small>
                          )}
                          {(kind !== 'users' || user?.limit) && (
                            <div className="bar">
                              <i style={{ width: `${percent}%`, background: user?.limit ? quotaBarColor(percent) : undefined }} />
                            </div>
                          )}
                        </td>
                        <td className="right">{formatBytes(r.download)}</td>
                        <td className="right">{formatBytes(r.upload)}</td>
                        <td className="right muted">
                          {r.active} / {r.connections}
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </Page>
  );
}
