import { useAtomValue } from 'jotai';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, CoreStopped, Empty, Page, SearchBox, Segmented, Tabs } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, askConfirm, attempt } from '~/store/app';
import type { StatsBucket, StatsKind, StatsResponse, StatsScope, UserAccountStats } from '~/types/calibox';
import { formatBytes, quotaBarColor } from '~/utils/format';
import { StatsHistory } from './StatsHistory';

export function useKindOptions(): { value: StatsKind; label: string }[] {
  const { tr } = useI18n();
  return [
    { value: 'outbounds', label: tr('节点', 'Nodes') },
    { value: 'apps', label: tr('程序', 'Apps') },
    { value: 'domains', label: tr('域名', 'Domains') },
    { value: 'inbounds', label: tr('入口', 'Inbounds') },
    { value: 'users', label: tr('用户', 'Users') },
  ];
}

export function StatsPage() {
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { running } = useCore();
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
    void load();
    const timer = window.setInterval(() => void load(), 4000);
    return () => window.clearInterval(timer);
  }, [load]);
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
    list = list.filter((r) => !q || r.key.toLowerCase().includes(q));
    return list.sort((a, b) => b.upload + b.download - a.upload - a.download).slice(0, 200);
  }, [stats, users, kind, search]);
  const top = Math.max(1, ...rows.map((r) => r.upload + r.download));

  const title = tr('统计', 'Statistics');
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
          <SearchBox value={search} placeholder={tr('搜索', 'Search')} onChange={setSearch} />
          {mode === 'totals' && (
            <Button
              onClick={() =>
                askConfirm({
                  title: tr('清零统计？', 'Reset statistics?'),
                  body: tr('已关闭连接的累计流量会清空，用户配额不受影响。', 'Totals of closed connections are cleared. User quotas stay.'),
                  action: tr('清零', 'Reset'),
                  run: async () => {
                    await attempt(() => caliboxApi.resetStats(api));
                    await load();
                  },
                })
              }
            >
              {tr('清零', 'Reset')}
            </Button>
          )}
        </>
      }
    >
      <div className="stats-modes">
        <Segmented
          label={tr('统计方式', 'Statistics view')}
          value={mode}
          onChange={setMode}
          options={[
            { value: 'totals', label: tr('累计', 'Totals') },
            { value: 'history', label: tr('历史', 'History') },
          ]}
        />
        <div className="grow" />
        {stats?.config.persist ? (
          <Segmented<StatsScope>
            label={tr('数据范围', 'Data')}
            value={scope}
            onChange={setScope}
            options={[
              { value: 'all', label: tr('已保存', 'Saved') },
              { value: 'runtime', label: tr('本次运行', 'This run') },
            ]}
          />
        ) : (
          stats && <span className="muted">{tr('只统计本次运行', 'This run only')}</span>
        )}
      </div>
      {mode === 'history' ? (
        <StatsHistory scope={scope} startedAt={stats?.startedAt} search={search} />
      ) : (
        <>
          <Tabs value={kind} onChange={setKind} options={kinds} />
          {rows.length === 0 ? (
            <Empty
              title={tr('还没有数据', 'No data yet')}
              hint={kind === 'apps' && !stats?.config.apps ? tr('配置里没有开启按程序统计。', 'Per-app statistics are off in the profile.') : undefined}
            />
          ) : (
            <div className="scroll">
              <table className="table num">
                <thead>
                  <tr>
                    <th>{tr('名称', 'Name')}</th>
                    <th style={{ width: '24%' }}>{kind === 'users' ? tr('配额', 'Quota') : tr('占比', 'Share')}</th>
                    <th className="right" style={{ width: 92 }}>
                      {tr('下载', 'Down')}
                    </th>
                    <th className="right" style={{ width: 92 }}>
                      {tr('上传', 'Up')}
                    </th>
                    <th className="right" style={{ width: 118 }}>
                      {tr('连接 / 累计', 'Open / total')}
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
                              {formatBytes(used)} / {user?.limit ? formatBytes(user.limit) : tr('不限', 'unlimited')}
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
