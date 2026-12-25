import { useAtomValue } from 'jotai';
import { ArrowRightLeft, RotateCcw, Search } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { Badge, Button, Card, EmptyState, Modal } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom, notify } from '~/store/app';
import type { DialerInfo } from '~/types/calibox';

export function DialerModal({
  outboundName,
  onClose,
  onUpdated,
}: {
  outboundName: string;
  onClose: () => void;
  onUpdated: () => void;
}) {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const [info, setInfo] = useState<DialerInfo | null>(null);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setLoading(true);
    void caliboxApi
      .getDialers(apiConfig)
      .then((res) => setInfo(res.dialers[outboundName] ?? null))
      .catch((err) => notify(err instanceof Error ? err.message : String(err), 'error'))
      .finally(() => setLoading(false));
  }, [apiConfig, outboundName]);

  const handleSet = async (choice: string) => {
    setBusy(true);
    try {
      await caliboxApi.setDialer(apiConfig, outboundName, choice);
      notify(`${outboundName} -> ${choice}`, 'success');
      onUpdated();
      onClose();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  const handleReset = async () => {
    setBusy(true);
    try {
      await caliboxApi.resetDialer(apiConfig, outboundName);
      notify(isZh ? '已恢复默认前置跳板' : 'Dialer reset to default', 'success');
      onUpdated();
      onClose();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      title={`${isZh ? '前置跳板 (Dialer)' : 'Dialer Override'}: ${outboundName}`}
      onClose={onClose}
      footer={
        <>
          {info?.override && (
            <Button variant="danger" disabled={busy} onClick={() => void handleReset()}>
              <RotateCcw size={13} />
              {isZh ? '恢复默认' : 'Reset Default'}
            </Button>
          )}
          <Button variant="outline" onClick={onClose}>
            {isZh ? '关闭' : 'Close'}
          </Button>
        </>
      }
    >
      {loading ? (
        <div style={{ padding: 20, color: 'var(--text-muted)' }}>{isZh ? '加载中...' : 'Loading...'}</div>
      ) : !info ? (
        <EmptyState title={isZh ? '该出站无可选前置跳板' : 'No dialer config for this outbound'} />
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            <Badge>{isZh ? '默认' : 'Default'}: {info.default}</Badge>
            <Badge tone="accent">{isZh ? '当前选择' : 'Selected'}: {info.selected}</Badge>
            <Badge tone="success">{isZh ? '实际解析' : 'Now'}: {info.now}</Badge>
          </div>
          {info.groups.map((grp) => (
            <div key={grp.name} style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
              <div style={{ fontWeight: 600, fontSize: 12.5, display: 'flex', justifyContent: 'space-between' }}>
                <span>{grp.name}</span>
                <Button size="sm" variant={info.selected === grp.name ? 'primary' : 'outline'} disabled={busy} onClick={() => void handleSet(grp.name)}>
                  {isZh ? '跟随此组' : 'Follow Group'} ({grp.now})
                </Button>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
                {grp.all.map((member) => (
                  <Button
                    key={member}
                    size="sm"
                    variant={info.selected === member ? 'primary' : 'outline'}
                    disabled={busy}
                    onClick={() => void handleSet(member)}
                  >
                    {member}
                  </Button>
                ))}
              </div>
            </div>
          ))}
        </div>
      )}
    </Modal>
  );
}

export function DialersPanel() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const [dialers, setDialers] = useState<DialerInfo[]>([]);
  const [query, setQuery] = useState('');
  const [busyName, setBusyName] = useState<string | null>(null);

  const load = useCallback(async () => {
    if (coreStatus.state !== 'running') {
      setDialers([]);
      return;
    }
    try {
      const res = await caliboxApi.getDialers(apiConfig);
      setDialers(Object.values(res.dialers).sort((a, b) => a.name.localeCompare(b.name)));
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    }
  }, [apiConfig, coreStatus.state]);

  useEffect(() => {
    void load();
  }, [load]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return dialers;
    return dialers.filter(
      (d) =>
        d.name.toLowerCase().includes(q) ||
        d.now.toLowerCase().includes(q) ||
        d.default.toLowerCase().includes(q),
    );
  }, [dialers, query]);

  const handleChange = async (name: string, choice: string) => {
    setBusyName(name);
    try {
      await caliboxApi.setDialer(apiConfig, name, choice);
      await load();
      notify(`${name} -> ${choice}`, 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyName(null);
    }
  };

  const handleReset = async (name: string) => {
    setBusyName(name);
    try {
      await caliboxApi.resetDialer(apiConfig, name);
      await load();
      notify(isZh ? `已恢复 ${name} 默认跳板` : `Reset ${name}`, 'success');
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err), 'error');
    } finally {
      setBusyName(null);
    }
  };

  return (
    <Card>
      <div className="toolbar-row" style={{ marginBottom: 12, justifyContent: 'space-between' }}>
        <div style={{ position: 'relative', flex: '1 1 240px', maxWidth: 360 }}>
          <input
            className="m-input"
            data-search-input="true"
            placeholder={isZh ? '搜索出站或跳板...' : 'Search outbounds or dialers...'}
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
        </div>
        <Button size="sm" variant="outline" onClick={() => void load()}>
          <Search size={13} />
          {isZh ? '刷新' : 'Refresh'}
        </Button>
      </div>
      {filtered.length === 0 ? (
        <EmptyState
          icon={<ArrowRightLeft size={28} />}
          title={isZh ? '暂无可配置前置跳板的出站' : 'No dialers found'}
        />
      ) : (
        <div className="data-table-wrap">
          <table className="data-table">
            <thead>
              <tr>
                <th>{isZh ? '出站' : 'Outbound'}</th>
                <th>{isZh ? '默认' : 'Default'}</th>
                <th>{isZh ? '当前解析' : 'Resolved Now'}</th>
                <th>{isZh ? '选择覆盖' : 'Select Upstream'}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {filtered.map((d) => {
                const options = Array.from(
                  new Set([
                    d.default,
                    ...d.groups.flatMap((g) => [g.name, ...g.all]),
                    ...(d.candidates ?? []),
                  ]),
                ).filter(Boolean);
                return (
                  <tr key={d.name}>
                    <td style={{ fontWeight: 600 }}>{d.name}</td>
                    <td><Badge>{d.default}</Badge></td>
                    <td>
                      <Badge tone={d.override ? 'accent' : 'default'}>{d.now}</Badge>
                    </td>
                    <td>
                      <select
                        value={d.selected}
                        disabled={busyName === d.name || d.locked}
                        onChange={(e) => void handleChange(d.name, e.target.value)}
                        style={{ minWidth: 180 }}
                      >
                        {options.map((opt) => (
                          <option key={opt} value={opt}>
                            {opt}
                          </option>
                        ))}
                      </select>
                    </td>
                    <td style={{ textAlign: 'right' }}>
                      {d.override && (
                        <Button size="sm" variant="danger" disabled={busyName === d.name} onClick={() => void handleReset(d.name)}>
                          {isZh ? '恢复' : 'Reset'}
                        </Button>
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
  );
}
