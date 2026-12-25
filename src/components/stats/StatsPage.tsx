import { useAtomValue } from 'jotai';
import { BarChart3, RefreshCw, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Button, Card, EmptyState, Modal, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { StatsBucket, StatsConfigFlags, StatsResponse } from '~/types/calibox';
import { formatBytes } from '~/utils/format';

type BucketKey = 'outbounds' | 'inbounds' | 'apps' | 'users' | 'domains';

function describeStatsScope(cfg: StatsConfigFlags, isZh: boolean): string {
  if (isZh) {
    const parts: string[] = [];
    if (cfg.apps) parts.push('应用');
    if (cfg.users) parts.push('用户');
    const detail = parts.length > 0 ? `含按${parts.join('与')}归属统计` : '记录节点与域名流量';
    return cfg.persist ? `重启后保留累计流量，${detail}` : `仅统计本次运行流量，${detail}`;
  }
  const parts: string[] = [];
  if (cfg.apps) parts.push('per-app');
  if (cfg.users) parts.push('per-user');
  const detail = parts.length > 0 ? `Includes ${parts.join(' & ')} attribution` : 'Outbound & domain totals';
  return cfg.persist ? `Saved across restarts · ${detail}` : `Current session only · ${detail}`;
}

export function StatsPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [stats, setStats] = useState<StatsResponse | null>(null);
  const [bucket, setBucket] = useState<BucketKey>('outbounds');
  const [search, setSearch] = useState('');
  const [confirmResetOpen, setConfirmResetOpen] = useState(false);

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
    const timer = window.setInterval(() => void load(), 4000);
    return () => window.clearInterval(timer);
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
          <EmptyState
            icon={<BarChart3 size={30} />}
            title={isZh ? '内核未运行' : 'Core is not running'}
            hint={isZh ? '启动内核后可查看各节点、应用与域名的流量分布。' : 'Start the core in Overview to inspect traffic statistics.'}
          />
        </Card>
      </div>
    );
  }

  return (
    <div className="app-page-inner">
      {stats && (
        <div className="stat-kpi-grid">
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '累计下行' : 'Total Download'}
            </span>
            <strong className="tabular nowrap" style={{ fontSize: 21 }}>
              {formatBytes(stats.downloadTotal)}
            </strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '累计上行' : 'Total Upload'}
            </span>
            <strong className="tabular nowrap" style={{ fontSize: 21 }}>
              {formatBytes(stats.uploadTotal)}
            </strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '活动 / 累计连接' : 'Active / Total Connections'}
            </span>
            <strong className="tabular nowrap" style={{ fontSize: 21 }}>
              {stats.activeConnections} / {stats.totalConnections}
            </strong>
          </div>
          <div className="stat-tile">
            <span style={{ fontSize: 12, color: 'var(--text-muted)' }}>
              {isZh ? '统计范围' : 'Collection Scope'}
            </span>
            <span style={{ fontSize: 12.5, lineHeight: 1.4, color: 'var(--text)' }}>
              {describeStatsScope(stats.config, isZh)}
            </span>
          </div>
        </div>
      )}

      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <Segmented
          value={bucket}
          ariaLabel={isZh ? '统计维度切换' : 'Traffic dimension'}
          onChange={setBucket}
          options={[
            { value: 'outbounds', label: isZh ? '出站节点' : 'Outbounds' },
            { value: 'inbounds', label: isZh ? '本地入站' : 'Inbounds' },
            { value: 'apps', label: isZh ? '应用程序' : 'Apps' },
            { value: 'users', label: isZh ? '入站用户' : 'Users' },
            { value: 'domains', label: isZh ? '目标域名' : 'Domains' },
          ]}
        />
        <div className="toolbar-row">
          <input
            className="m-input"
            data-search-input="true"
            style={{ width: 190 }}
            placeholder={isZh ? '搜索名称…' : 'Search...'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          <Button
            size="icon"
            variant="outline"
            title={isZh ? '刷新统计数据' : 'Refresh statistics'}
            aria-label={isZh ? '刷新统计数据' : 'Refresh statistics'}
            onClick={() => void load()}
          >
            <RefreshCw size={14} />
          </Button>
          <Button size="sm" variant="danger" onClick={() => setConfirmResetOpen(true)}>
            <Trash2 size={13} />
            {isZh ? '重置统计' : 'Reset'}
          </Button>
        </div>
      </div>

      <Card>
        {rows.length === 0 ? (
          <EmptyState title={isZh ? '暂无统计数据' : 'No traffic entries recorded yet'} />
        ) : (
          <div className="data-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th style={{ width: '32%' }}>{isZh ? '名称' : 'Name'}</th>
                  <th className="num" style={{ width: '15%' }}>{isZh ? '下行流量' : 'Download'}</th>
                  <th className="num" style={{ width: '15%' }}>{isZh ? '上行流量' : 'Upload'}</th>
                  <th style={{ width: '24%' }}>{isZh ? '合计与占比' : 'Total & Share'}</th>
                  <th className="num" style={{ width: '14%' }}>{isZh ? '活动 / 总连接' : 'Conns'}</th>
                </tr>
              </thead>
              <tbody>
                {rows.slice(0, 200).map((r) => {
                  const total = r.upload + r.download;
                  return (
                    <tr key={r.key}>
                      <td className="mono" style={{ fontWeight: 500 }} title={r.key}>
                        {r.key}
                      </td>
                      <td className="num">{formatBytes(r.download)}</td>
                      <td className="num">{formatBytes(r.upload)}</td>
                      <td>
                        <div className="tabular nowrap" style={{ fontSize: 11.5, marginBottom: 4 }}>
                          {formatBytes(total)}
                        </div>
                        <div className="progress-track">
                          <div
                            className="progress-fill"
                            style={{ width: `${(total / maxTotal) * 100}%` }}
                          />
                        </div>
                      </td>
                      <td className="num">
                        {r.active} / {r.connections}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </Card>

      {confirmResetOpen && (
        <Modal
          title={isZh ? '确认重置流量统计' : 'Reset Traffic Statistics'}
          onClose={() => setConfirmResetOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmResetOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={async () => {
                  await caliboxApi.resetStats(apiConfig);
                  setConfirmResetOpen(false);
                  await load();
                  notify(isZh ? '历史流量统计已清空' : 'Traffic statistics cleared', 'success');
                }}
              >
                <Trash2 size={13} />
                {isZh ? '确认重置' : 'Reset'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? '此操作将清除已关闭连接的历史累计流量（当前活动连接与受限用户的配额计数保持不变）。是否继续？'
              : 'This clears accumulated traffic from closed connections while keeping active connections open.'}
          </p>
        </Modal>
      )}
    </div>
  );
}
