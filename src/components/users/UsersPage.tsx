import { useAtomValue } from 'jotai';
import { RefreshCw, Users } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { UserAccountStats } from '~/types/calibox';
import { formatBytes } from '~/utils/format';

export function UsersPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [users, setUsers] = useState<UserAccountStats[]>([]);
  const [search, setSearch] = useState('');

  const load = useCallback(async () => {
    if (!isRunning) {
      setUsers([]);
      return;
    }
    try {
      const res = await caliboxApi.getUsers(apiConfig);
      setUsers(Object.values(res.users ?? {}));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    void load();
    if (!isRunning) return;
    const t = window.setInterval(() => void load(), 5000);
    return () => window.clearInterval(t);
  }, [load, isRunning]);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return users;
    return users.filter((u) => u.name.toLowerCase().includes(q));
  }, [users, search]);

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState icon={<Users size={32} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <input className="m-input" data-search-input="true" style={{ width: 240 }} placeholder={isZh ? '搜索用户...' : 'Search users...'} value={search} onChange={(e) => setSearch(e.target.value)} />
        <Button size="icon" variant="outline" onClick={() => void load()}>
          <RefreshCw size={14} />
        </Button>
      </div>

      <Card>
        {filtered.length === 0 ? (
          <EmptyState icon={<Users size={28} />} title={isZh ? '暂无用户流量记录' : 'No user records'} />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{isZh ? '用户名' : 'User'}</th>
                  <th>{isZh ? '活动会话' : 'Active'}</th>
                  <th>{isZh ? '下行' : 'Download'}</th>
                  <th>{isZh ? '上行' : 'Upload'}</th>
                  <th>{isZh ? '配额进度' : 'Quota'}</th>
                </tr>
              </thead>
              <tbody>
                {filtered.map((u) => {
                  const used = u.upload + u.download;
                  const pct = u.limit && u.limit > 0 ? Math.min(100, (used / u.limit) * 100) : 0;
                  return (
                    <tr key={u.name}>
                      <td style={{ fontWeight: 600 }}>{u.name}</td>
                      <td><Badge tone={u.active > 0 ? 'success' : 'default'}>{u.active}</Badge></td>
                      <td className="tabular">{formatBytes(u.download)}</td>
                      <td className="tabular">{formatBytes(u.upload)}</td>
                      <td style={{ minWidth: 180 }}>
                        {u.limit && u.limit > 0 ? (
                          <>
                            <div className="tabular" style={{ fontSize: 11.5, marginBottom: 3 }}>
                              {formatBytes(used)} / {formatBytes(u.limit)}
                            </div>
                            <div className="progress-track">
                              <div className="progress-fill" style={{ width: `${pct}%` }} />
                            </div>
                          </>
                        ) : (
                          <Badge>{formatBytes(used)} · ∞</Badge>
                        )}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </div>
  );
}
