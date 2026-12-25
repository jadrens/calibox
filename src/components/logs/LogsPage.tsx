import { useAtomValue } from 'jotai';
import { FolderOpen, Pause, Play, RefreshCw, ScrollText, Trash2 } from 'lucide-react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { Button, Card, EmptyState, Modal, Segmented } from '~/components/shared';
import { useI18n } from '~/i18n';
import { apiConfigAtom, coreStatusAtom } from '~/store/app';
import type { LogEntry } from '~/types/calibox';

type LogSource = 'ws' | 'file';

function formatLogLevelLabel(level: string, isZh: boolean): string {
  const norm = level.toLowerCase();
  if (isZh) {
    switch (norm) {
      case 'debug':
        return '调试';
      case 'info':
        return '信息';
      case 'warning':
      case 'warn':
        return '警告';
      case 'error':
        return '错误';
      default:
        return level;
    }
  }
  switch (norm) {
    case 'debug':
      return 'DEBUG';
    case 'info':
      return 'INFO';
    case 'warning':
    case 'warn':
      return 'WARN';
    case 'error':
      return 'ERROR';
    default:
      return level.toUpperCase();
  }
}

function logBadgeClass(level: string): string {
  const norm = level.toLowerCase();
  if (norm === 'error') return 'm-badge m-badge-danger log-level-badge';
  if (norm === 'warning' || norm === 'warn') return 'm-badge m-badge-warning log-level-badge';
  return 'm-badge log-level-badge';
}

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
  const [confirmClearOpen, setConfirmClearOpen] = useState(false);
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
      setFileLines(res?.lines ?? []);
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
    return entries.filter(
      (e) => e.payload.toLowerCase().includes(q) || e.type.toLowerCase().includes(q),
    );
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
            ariaLabel={isZh ? '日志来源' : 'Log source'}
            onChange={setSource}
            options={[
              { value: 'ws', label: isZh ? '实时日志' : 'Live Logs' },
              { value: 'file', label: isZh ? '日志文件' : 'Log File' },
            ]}
          />
          <input
            className="m-input"
            data-search-input="true"
            style={{ width: 200 }}
            placeholder={isZh ? '过滤日志内容…' : 'Filter logs...'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
        </div>
        <div className="toolbar-row">
          {source === 'ws' ? (
            <>
              <select
                aria-label={isZh ? '最低日志级别' : 'Minimum log level'}
                value={level}
                onChange={(e) => setLevel(e.target.value)}
              >
                <option value="debug">{isZh ? '调试及以上' : 'Debug & above'}</option>
                <option value="info">{isZh ? '信息及以上' : 'Info & above'}</option>
                <option value="warning">{isZh ? '警告及以上' : 'Warning & above'}</option>
                <option value="error">{isZh ? '仅看错误' : 'Error only'}</option>
              </select>
              <Button
                size="icon"
                variant="outline"
                title={paused ? (isZh ? '继续滚动日志' : 'Resume logs') : isZh ? '暂停日志' : 'Pause logs'}
                aria-label={paused ? (isZh ? '继续滚动日志' : 'Resume logs') : isZh ? '暂停日志' : 'Pause logs'}
                onClick={() => setPaused((v) => !v)}
              >
                {paused ? <Play size={14} /> : <Pause size={14} />}
              </Button>
              <Button
                size="icon"
                variant="outline"
                disabled={entries.length === 0}
                title={isZh ? '清空记录' : 'Clear logs'}
                aria-label={isZh ? '清空记录' : 'Clear logs'}
                onClick={() => setConfirmClearOpen(true)}
              >
                <Trash2 size={14} />
              </Button>
            </>
          ) : (
            <>
              <Button
                size="icon"
                variant="outline"
                title={isZh ? '重新读取日志文件' : 'Reload log file'}
                aria-label={isZh ? '重新读取日志文件' : 'Reload log file'}
                onClick={() => void loadFileTail()}
              >
                <RefreshCw size={14} />
              </Button>
              <Button size="sm" variant="outline" onClick={() => void tauriApi.openAppDir('logs')}>
                <FolderOpen size={13} />
                {isZh ? '打开日志目录' : 'Open Logs Folder'}
              </Button>
            </>
          )}
        </div>
      </div>

      <Card style={{ padding: '10px 14px' }}>
        {source === 'ws' ? (
          !isRunning ? (
            <EmptyState
              icon={<ScrollText size={28} />}
              title={isZh ? '内核未运行' : 'Core is not running'}
              hint={isZh ? '启动内核后将实时接收运行日志，也可切换至「日志文件」查看历史记录。' : 'Start the core to view live logs, or switch to Log File for past runs.'}
            />
          ) : filteredEntries.length === 0 ? (
            <EmptyState title={isZh ? '等待新的日志输出…' : 'Waiting for log entries...'} />
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', maxHeight: 560, overflowY: 'auto' }}>
              {filteredEntries.map((e) => (
                <div key={e.id} className="log-row mono">
                  <span className="log-time">{e.time}</span>
                  <span className={logBadgeClass(e.type)}>
                    {formatLogLevelLabel(e.type, isZh)}
                  </span>
                  <span className="log-payload">{e.payload}</span>
                </div>
              ))}
            </div>
          )
        ) : (
          <div className="code-block" style={{ maxHeight: 540 }}>
            {filteredFile.length > 0
              ? filteredFile.join('\n')
              : isZh
                ? '日志文件暂无内容'
                : 'Log file is empty'}
          </div>
        )}
      </Card>

      {confirmClearOpen && (
        <Modal
          title={isZh ? '确认清空日志记录' : 'Clear Live Logs'}
          onClose={() => setConfirmClearOpen(false)}
          footer={
            <>
              <Button variant="outline" onClick={() => setConfirmClearOpen(false)}>
                {isZh ? '取消' : 'Cancel'}
              </Button>
              <Button
                variant="danger"
                onClick={() => {
                  setEntries([]);
                  setConfirmClearOpen(false);
                }}
              >
                <Trash2 size={13} />
                {isZh ? '确认清空' : 'Clear'}
              </Button>
            </>
          }
        >
          <p style={{ margin: 0, fontSize: 13.5, lineHeight: 1.55 }}>
            {isZh
              ? '此操作将清空当前页面的实时日志列表（本地日志文件不受影响）。是否继续？'
              : 'This clears the current live log buffer while keeping saved log files intact.'}
          </p>
        </Modal>
      )}
    </div>
  );
}
