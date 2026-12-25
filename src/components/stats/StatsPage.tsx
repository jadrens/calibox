import { useAtomValue } from 'jotai';
import { BarChart3, RefreshCw, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { StatsBucket, StatsResponse } from '~/types/calibox';
import { formatBytes } from '~/utils/format';

type BucketKey = 'outbounds' | 'inbounds' | 'apps' | 'users' | 'domains';

export function StatsPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [stats, setStats] = useState<StatsResponse | null>(null);
  const [bucket, setBucket] = useState<BucketKey>('outbounds');
  const [search, setSearch] = useState('');

  const load = useCallback(async () => {
    if (!isRunning) {
      setStats(null);
      return;
    }
    try {
      setStats(await caliboxApi.getStats(apiConfig));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, isRunning]);

  useEffect(() => {
    void load();
    if (!isRunning) return;
    const t = window.setInterval(() => void load(), 4000);
    return () => window.clearInterval(t);
  }, [load, isRunning]);

  const rows = useMemo<StatsBucket[]>(() => {
    if (!stats) return [];
    const list = [...(stats[bucket] ?? [])];
    const q = search.trim().toLowerCase();
    const filtered = q ? list.filter((i) => i.key.toLowerCase().includes(q)) : list;
    return filtered.sort((a, b) => b.upload + b.download - (a.upload + a.download));
  }, [stats, bucket, search]);

  const maxTotal = useMemo(() => {
    return Math.max(1, ...rows.map((r) => r.upload + r.download));
  }, [rows]);

  if (!isRunning) {
    return (
      <div className="app-page-inner">
        <Card>
          <EmptyState icon={<BarChart3 size={32} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      {stats && (
        <div className="stat-kpi-grid">
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>{isZh ? '累计下行' : 'Total Download'}</span>
            <strong className="tabular" style={{ fontSize: 22 }}>{formatBytes(stats.downloadTotal)}</strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>{isZh ? '累计上行' : 'Total Upload'}</span>
            <strong className="tabular" style={{ fontSize: 22 }}>{formatBytes(stats.uploadTotal)}</strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>{isZh ? '活动 / 总连接' : 'Active / Total Conns'}</span>
            <strong className="tabular" style={{ fontSize: 22 }}>{stats.activeConnections} / {stats.totalConnections}</strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>{isZh ? '持久化标记' : 'Flags'}</span>
            <div style={{ display: 'flex', gap: 4, flexWrap: 'wrap', marginTop: 4 }}>
              <Badge tone={stats.config.persist ? 'success' : 'default'}>persist</Badge>
              <Badge tone={stats.config.apps ? 'success' : 'default'}>apps</Badge>
              <Badge tone={stats.config.users ? 'success' : 'default'}>users</Badge>
            </div>
          </div>
        </div>
      )}

      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <Segmented
          value={bucket}
          onChange={setBucket}
          options={[
            { value: 'outbounds', label: isZh ? '出站' : 'Outbounds' },
            { value: 'inbounds', label: isZh ? '入站' : 'Inbounds' },
            { value: 'apps', label: isZh ? '应用' : 'Apps' },
            { value: 'users', label: isZh ? '用户' : 'Users' },
            { value: 'domains', label: isZh ? '域名' : 'Domains' },
          ]}
        />
        <div className="toolbar-row">
          <input className="m-input" data-search-input="true" style={{ width: 200 }} placeholder={isZh ? '搜索...' : 'Search...'} value={search} onChange={(e) => setSearch(e.target.value)} />
          <Button size="icon" variant="outline" onClick={() => void load()}>
            <RefreshCw size={14} />
          </Button>
          <Button
            size="sm"
            variant="danger"
            onClick={async () => {
              await caliboxApi.resetStats(apiConfig);
              await load();
              notify(isZh ? '统计已重置' : 'Stats reset', 'success');
            }}
          >
            <Trash2 size={13} />
            {isZh ? '重置' : 'Reset'}
          </Button>
        </div>
      </div>

      <Card>
        {rows.length === 0 ? (
          <EmptyState title={isZh ? '暂无统计数据' : 'No stats entries'} />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>{isZh ? '名称' : 'Key'}</th>
                  <th>{isZh ? '下行' : 'Download'}</th>
                  <th>{isZh ? '上行' : 'Upload'}</th>
                  <th>{isZh ? '合计 / 占比' : 'Total / Share'}</th>
                  <th>{isZh ? '连接数' : 'Conns'}</th>
                </tr>
              </thead>
              <tbody>
                {rows.slice(0, 200).map((r) => {
                  const total = r.upload + r.download;
                  return (
                    <tr key={r.key}>
                      <td className="mono" style={{ fontWeight: 500 }}>{r.key}</td>
                      <td className="tabular">{formatBytes(r.download)}</td>
                      <td className="tabular">{formatBytes(r.upload)}</td>
                      <td style={{ minWidth: 160 }}>
                        <div className="tabular" style={{ fontSize: 11.5, marginBottom: 3 }}>{formatBytes(total)}</div>
                        <div className="progress-track">
                          <div className="progress-fill" style={{ width: `${(total / maxTotal) * 100}%` }} />
                        </div>
                      </td>
                      <td className="tabular">{r.active} / {r.connections}</td>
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
