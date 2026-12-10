import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { save } from '@tauri-apps/plugin-dialog';
import { useAtomValue } from 'jotai';
import { Copy, Download, FileText, Pause, Play, Search, Trash2 } from 'lucide-react';
import { tauriApi } from '../../api/tauri';
import { useI18n } from '../../i18n';
import {
  appendLogBatch,
  filterLogs,
  formatLogTime,
  mergeTailLogs,
  type LogItem,
} from '../../modules/logs/utils';
import { coreStatusAtom, notify, useMihomoClient } from '../../store/app';
import type { LogLevel } from '../../types/mihomo';
import { VirtualList } from '../shared';
import styles from './LogsPage.module.css';

const MAX_LOG_ENTRIES = 5000;

function formatLogLine(item: LogItem): string {
  return `[${item.time}] [${item.type.toUpperCase()}] ${item.payload}`;
}

export function LogsPage() {
  const { t, lang } = useI18n();
  const coreStatus = useAtomValue(coreStatusAtom);
  const client = useMihomoClient();

  const [logs, setLogs] = useState<LogItem[]>([]);
  const [streamLevel, setStreamLevel] = useState<LogLevel>('info');
  const [levelFilter, setLevelFilter] = useState<LogLevel | 'all'>('all');
  const [query, setQuery] = useState('');
  const [paused, setPaused] = useState(false);
  const [loadingTail, setLoadingTail] = useState(false);

  const nextIdRef = useRef(1);
  const pausedRef = useRef(paused);
  const pendingRef = useRef<LogItem[]>([]);

  useEffect(() => {
    pausedRef.current = paused;
  }, [paused]);

  const tr = useCallback((en: string, zh: string) => (lang === 'zh' ? zh : en), [lang]);

  const applyTailLines = useCallback((lines: string[]) => {
    setLogs((prev) => mergeTailLogs(prev, lines, () => nextIdRef.current++, MAX_LOG_ENTRIES));
  }, []);

  const loadTail = useCallback(async () => {
    try {
      setLoadingTail(true);
      const res = await tauriApi.readCoreLogTail(300);
      applyTailLines(res.lines);
    } catch (err) {
      notify(String(err), 'error');
    } finally {
      setLoadingTail(false);
    }
  }, [applyTailLines]);

  useEffect(() => {
    let cancelled = false;
    void tauriApi
      .readCoreLogTail(300)
      .then((res) => {
        if (!cancelled) applyTailLines(res.lines);
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [applyTailLines]);

  useEffect(() => {
    const onRefresh = () => {
      void loadTail();
    };
    window.addEventListener('calibox:refresh', onRefresh);
    return () => window.removeEventListener('calibox:refresh', onRefresh);
  }, [loadTail]);

  useEffect(() => {
    if (coreStatus.state !== 'running') return;
    const unsubscribe = client.subscribeLogs(streamLevel, (entry) => {
      if (pausedRef.current) return;
      pendingRef.current.push({
        id: nextIdRef.current++,
        type: entry.type,
        payload: entry.payload,
        time: formatLogTime(entry.time),
        source: 'ws',
      });
    });
    return () => unsubscribe();
  }, [client, coreStatus.state, streamLevel]);

  useEffect(() => {
    if (coreStatus.state !== 'running' || paused) {
      pendingRef.current = [];
      return;
    }
    const timer = window.setInterval(() => {
      if (pendingRef.current.length === 0) return;
      const batch = pendingRef.current;
      pendingRef.current = [];
      setLogs((prev) => appendLogBatch(prev, batch, MAX_LOG_ENTRIES));
    }, 100);
    return () => {
      window.clearInterval(timer);
      pendingRef.current = [];
    };
  }, [coreStatus.state, paused]);

  const visibleLogs = useMemo(
    () => filterLogs(logs, query, levelFilter),
    [logs, query, levelFilter]
  );

  const handleCopyLine = async (item: LogItem) => {
    try {
      await navigator.clipboard.writeText(formatLogLine(item));
      notify(t('logs.copied', 'Log line copied'), 'info');
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const handleExport = async () => {
    if (visibleLogs.length === 0) return;
    try {
      const destPath = await save({
        defaultPath: 'calibox-logs.log',
        filters: [{ name: 'Log', extensions: ['log', 'txt'] }],
      });
      if (!destPath) return;
      const text = `${visibleLogs.map(formatLogLine).join('\n')}\n`;
      await tauriApi.exportTextFile(destPath, text);
      notify(tr('Logs exported', '日志已导出'), 'success');
    } catch (err) {
      notify(String(err), 'error');
    }
  };

  const levelClass = (lvl: string) => {
    switch (lvl.toLowerCase()) {
      case 'error':
        return styles.levelError;
      case 'warning':
      case 'warn':
        return styles.levelWarning;
      case 'info':
        return styles.levelInfo;
      default:
        return styles.levelDebug;
    }
  };

  return (
    <div className={styles.page}>
      <div className={styles.toolbar}>
        <div className={styles.leftControls}>
          <div className={styles.searchWrap}>
            <Search size={14} className={styles.searchIcon} />
            <input
              data-search-input="true"
              className={styles.searchInput}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder={tr('Filter logs...', '搜索日志内容...')}
            />
          </div>

          <select
            className={styles.select}
            value={streamLevel}
            onChange={(e) => setStreamLevel(e.target.value as LogLevel)}
            title={tr('WebSocket stream level', '实时日志流级别')}
          >
            <option value="debug">WS: Debug</option>
            <option value="info">WS: Info</option>
            <option value="warning">WS: Warning</option>
            <option value="error">WS: Error</option>
          </select>

          <select
            className={styles.select}
            value={levelFilter}
            onChange={(e) => setLevelFilter(e.target.value as LogLevel | 'all')}
            title={tr('Display filter', '显示过滤')}
          >
            <option value="all">{tr('All Levels', '全部级别')}</option>
            <option value="debug">Debug</option>
            <option value="info">Info</option>
            <option value="warning">Warning</option>
            <option value="error">Error</option>
          </select>
        </div>

        <div className={styles.rightControls}>
          <span className={styles.countBadge}>
            {visibleLogs.length} / {logs.length}
          </span>
          <button
            type="button"
            className={`${styles.btn} ${paused ? styles.btnActive : ''}`}
            onClick={() => setPaused((p) => !p)}
          >
            {paused ? <Play size={14} /> : <Pause size={14} />}
            {paused ? tr('Resume', '继续') : tr('Pause', '暂停')}
          </button>
          <button
            type="button"
            className={styles.btn}
            onClick={() => void loadTail()}
            disabled={loadingTail}
          >
            <FileText size={14} />
            {tr('Load Tail', '读取日志尾部')}
          </button>
          <button
            type="button"
            className={styles.btn}
            onClick={() => void handleExport()}
            disabled={visibleLogs.length === 0}
          >
            <Download size={14} />
            {t('logs.export', tr('Export', '导出'))}
          </button>
          <button
            type="button"
            className={styles.btn}
            onClick={() => {
              pendingRef.current = [];
              setLogs([]);
            }}
            disabled={logs.length === 0}
          >
            <Trash2 size={14} />
            {tr('Clear', '清空')}
          </button>
        </div>
      </div>

      <div className={styles.logList}>
        {visibleLogs.length === 0 ? (
          <div className={styles.empty}>
            {coreStatus.state !== 'running'
              ? tr(
                  'Core is stopped. Load file tail or start core to stream logs.',
                  '内核未运行。可读取日志文件尾部或启动内核以接收实时日志。'
                )
              : tr('No log entries match the current filter.', '暂无匹配的日志记录。')}
          </div>
        ) : (
          <div className={styles.listViewport}>
            <VirtualList
              items={visibleLogs}
              itemHeight={36}
              height="100%"
              overscan={12}
              getKey={(item) => item.id}
              renderItem={(item) => (
                <div
                  className={styles.logRow}
                  title={item.payload}
                  onDoubleClick={() => void handleCopyLine(item)}
                >
                  <span className={styles.time}>{item.time}</span>
                  <span className={`${styles.level} ${levelClass(item.type)}`}>{item.type}</span>
                  <span className={styles.payload}>{item.payload}</span>
                  <button
                    type="button"
                    className={styles.copyBtn}
                    title={t('logs.copy', tr('Copy log line', '复制日志'))}
                    aria-label={t('logs.copy', tr('Copy log line', '复制日志'))}
                    onClick={() => void handleCopyLine(item)}
                  >
                    <Copy size={12} />
                  </button>
                </div>
              )}
            />
          </div>
        )}
      </div>
    </div>
  );
}
