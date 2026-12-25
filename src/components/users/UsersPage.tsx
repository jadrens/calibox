import { useAtomValue } from 'jotai';
import { RefreshCw, Users } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { UserAccountStats } from '~/types/calibox';
import { formatBytes, quotaBarColor } from '~/utils/format';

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
    const timer = window.setInterval(() => void load(), 5000);
    return () => window.clearInterval(timer);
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
          <EmptyState
            icon={<Users size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后可查看入站账户的活动会话与配额用量。' : 'Start the core in Overview to monitor inbound user quotas.'}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <input
          className="m-input"
          data-search-input="true"
          style={{ width: 240 }}
          placeholder={isZh ? '搜索用户名…' : 'Search users...'}
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
        <Button
          size="icon"
          variant="outline"
          title={isZh ? '刷新用户状态' : 'Refresh users'}
          aria-label={isZh ? '刷新用户状态' : 'Refresh users'}
          onClick={() => void load()}
        >
          <RefreshCw size={14} />
        </Button>
      </div>

      <Card>
        {filtered.length === 0 ? (
          <EmptyState
            icon={<Users size={28} />}
            title={isZh ? '暂无入站用户流量记录' : 'No inbound user records'}
          />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th style={{ width: '22%' }}>{isZh ? '用户名' : 'User'}</th>
                  <th className="num" style={{ width: '14%' }}>{isZh ? '活动会话' : 'Active'}</th>
                  <th className="num" style={{ width: '17%' }}>{isZh ? '下行流量' : 'Download'}</th>
                  <th className="num" style={{ width: '17%' }}>{isZh ? '上行流量' : 'Upload'}</th>
                  <th style={{ width: '30%' }}>{isZh ? '配额使用情况' : 'Quota Usage'}</th>
                </tr>
              </thead>
              <tbody>
                {filtered.map((u) => {
                  const used = u.upload + u.download;
                  const pct = u.limit && u.limit > 0 ? Math.min(100, (used / u.limit) * 100) : 0;
                  return (
                    <tr key={u.name}>
                      <td style={{ fontWeight: 600 }}>{u.name}</td>
                      <td className="num">
                        <Badge tone={u.active > 0 ? 'success' : 'default'}>{u.active}</Badge>
                      </td>
                      <td className="num">{formatBytes(u.download)}</td>
                      <td className="num">{formatBytes(u.upload)}</td>
                      <td>
                        {u.limit && u.limit > 0 ? (
                          <>
                            <div
                              className="tabular nowrap"
                              style={{
                                fontSize: 11.5,
                                marginBottom: 4,
                                color:
                                  pct > 95
                                    ? 'var(--danger)'
                                    : pct > 80
                                      ? 'var(--warning)'
                                      : 'var(--text-muted)',
                              }}
                            >
                              {formatBytes(used)} / {formatBytes(u.limit)} ({pct.toFixed(0)}%)
                            </div>
                            <div className="progress-track">
                              <div
                                className="progress-fill"
                                style={{ width: `${pct}%`, background: quotaBarColor(pct) }}
                              />
                            </div>
                          </>
                        ) : (
                          <Badge className="tabular">
                            {formatBytes(used)} · {isZh ? '不限额' : 'Unlimited'}
                          </Badge>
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
