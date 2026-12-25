import { useAtomValue } from 'jotai';
import { FolderOpen, Pause, Play, RefreshCw, ScrollText, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Badge, Button, Card, EmptyState, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom } from '~/store/app';
import type { LogEntry } from '~/types/calibox';

type LogSource = 'ws' | 'file';

export function LogsPage() {
  const { isZh } = useI18n();
  const apiConfig = useAtomValue(apiConfigAtom);
  const coreStatus = useAtomValue(coreStatusAtom);
  const isRunning = coreStatus.state === 'running';

  const [source, setSource] = useState<LogSource>('ws');
  const [level, setLevel] = useState('info');
  const [paused, setPaused] = useState(false);
  const [search, setSearch] = useState('');
  const [entries, setEntries] = useState<LogEntry[]>([]);
  const [fileLines, setFileLines] = useState<string[]>([]);
  const [logPath, setLogPath] = useState('');
  const pausedRef = useRef(paused);

  useEffect(() => {
    pausedRef.current = paused;
  }, [paused]);

  useEffect(() => {
    if (!isRunning || source !== 'ws') return;
    const unsub = caliboxApi.subscribeLogs(apiConfig, level, (entry) => {
      if (pausedRef.current) return;
      setEntries((prev) => [entry, ...prev].slice(0, 600));
    });
    return () => unsub();
  }, [apiConfig, isRunning, level, source]);

  const loadFileTail = useCallback(async () => {
    try {
      const res = await tauriApi.readCoreLogTail(300);
      setFileLines(res.lines);
      setLogPath(res.path);
    } catch {
      // ignore
    }
  }, []);

  useEffect(() => {
    if (source === 'file') void loadFileTail();
  }, [source, loadFileTail]);

  const filteredEntries = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return entries;
    return entries.filter((e) => e.payload.toLowerCase().includes(q) || e.type.toLowerCase().includes(q));
  }, [entries, search]);

  const filteredFile = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return fileLines;
    return fileLines.filter((l) => l.toLowerCase().includes(q));
  }, [fileLines, search]);

  return (
    <div className="app-page-inner">
      <div className="toolbar-row" style={{ justifyContent: 'space-between' }}>
        <div className="toolbar-row">
          <Segmented
            value={source}
            onChange={setSource}
            options={[
              { value: 'ws', label: isZh ? '实时日志 (/logs)' : 'Live Stream' },
              { value: 'file', label: isZh ? '进程日志文件' : 'Process Log' },
            ]}
          />
          <input className="m-input" data-search-input="true" style={{ width: 200 }} placeholder={isZh ? '过滤关键字...' : 'Filter logs...'} value={search} onChange={(e) => setSearch(e.target.value)} />
        </div>
        <div className="toolbar-row">
          {source === 'ws' ? (
            <>
              <select value={level} onChange={(e) => setLevel(e.target.value)}>
                <option value="debug">debug</option>
                <option value="info">info</option>
                <option value="warning">warning</option>
                <option value="error">error</option>
              </select>
              <Button size="sm" variant="outline" onClick={() => setPaused((v) => !v)}>
                {paused ? <Play size={13} /> : <Pause size={13} />}
              </Button>
              <Button size="sm" variant="outline" onClick={() => setEntries([])}>
                <Trash2 size={13} />
              </Button>
            </>
          ) : (
            <>
              <Button size="sm" variant="outline" onClick={() => void loadFileTail()}>
                <RefreshCw size={13} />
              </Button>
              <Button size="sm" variant="outline" onClick={() => void tauriApi.openAppDir('logs')}>
                <FolderOpen size={13} />
                {isZh ? '打开目录' : 'Open Dir'}
              </Button>
            </>
          )}
        </div>
      </div>

      <Card>
        {source === 'ws' ? (
          !isRunning ? (
            <EmptyState icon={<ScrollText size={28} />} title={isZh ? '内核未运行' : 'Core is stopped'} />
          ) : filteredEntries.length === 0 ? (
            <EmptyState title={isZh ? '等待日志输出...' : 'Waiting for logs...'} />
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 4, maxHeight: 580, overflowY: 'auto' }}>
              {filteredEntries.map((e) => (
                <div key={e.id} className="mono" style={{ fontSize: 12, display: 'flex', gap: 8, padding: '3px 6px', borderBottom: '1px solid color-mix(in srgb, var(--border) 35%, transparent)' }}>
                  <span style={{ color: 'var(--text-muted)', flexShrink: 0 }}>{e.time}</span>
                  <Badge tone={e.type === 'error' ? 'danger' : e.type === 'warning' ? 'warning' : 'default'}>{e.type}</Badge>
                  <span style={{ wordBreak: 'break-word' }}>{e.payload}</span>
                </div>
              ))}
            </div>
          )
        ) : (
          <div>
            {logPath && <div style={{ fontSize: 11.5, color: 'var(--text-muted)', marginBottom: 8 }}>{logPath}</div>}
            <div className="code-block" style={{ maxHeight: 540 }}>
              {filteredFile.length > 0 ? filteredFile.join('\n') : (isZh ? '日志文件为空' : 'Log file is empty')}
            </div>
          </div>
        )}
      </Card>
    </div>
  );
}
