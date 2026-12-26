import { useAtom } from 'jotai';
import { FolderOpen, Pause, Play } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, Empty, Page, SearchBox, Segmented, Select } from '~/components/ui';
import { useI18n } from '~/i18n';
import { attempt, logEntriesAtom, logLevelAtom, logPausedAtom } from '~/store/app';

export function LogsPage() {
  const { tr } = useI18n();
  const { running } = useCore();
  const [entries, setEntries] = useAtom(logEntriesAtom);
  const [level, setLevel] = useAtom(logLevelAtom);
  const [paused, setPaused] = useAtom(logPausedAtom);
  const [source, setSource] = useState<'live' | 'file'>(running ? 'live' : 'file');
  const [lines, setLines] = useState<string[]>([]);
  const [search, setSearch] = useState('');

  const load = useCallback(async () => {
    const res = await attempt(() => tauriApi.readCoreLogTail(500));
    setLines([...(res?.lines ?? [])].reverse());
  }, []);
  useEffect(() => {
    if (source === 'file') void load();
  }, [source, load]);
  useRefresh(load);

  const q = search.trim().toLowerCase();
  const live = entries.filter((e) => !q || `${e.type}\n${e.payload}`.toLowerCase().includes(q));
  const file = lines.filter((l) => !q || l.toLowerCase().includes(q));
  const names: Record<string, string> = {
    debug: tr('调试', 'DEBUG'),
    info: tr('信息', 'INFO'),
    warning: tr('警告', 'WARN'),
    warn: tr('警告', 'WARN'),
    error: tr('错误', 'ERROR'),
  };
  const colors: Record<string, string> = { error: 'var(--danger)', warning: 'var(--warning)', warn: 'var(--warning)' };

  return (
    <Page
      fill
      title={tr('日志', 'Logs')}
      tools={
        <>
          <Segmented
            value={source}
            label={tr('来源', 'Source')}
            onChange={setSource}
            options={[
              { value: 'live', label: tr('实时', 'Live') },
              { value: 'file', label: tr('文件', 'File') },
            ]}
          />
          <SearchBox value={search} placeholder={tr('搜索日志', 'Search logs')} onChange={setSearch} />
          {source === 'live' ? (
            <>
              <Select
                label={tr('级别', 'Level')}
                value={level}
                onChange={setLevel}
                options={[
                  { value: 'debug', label: tr('全部', 'All') },
                  { value: 'info', label: tr('信息以上', 'Info and up') },
                  { value: 'warning', label: tr('警告以上', 'Warnings and up') },
                  { value: 'error', label: tr('只看错误', 'Errors only') },
                ]}
              />
              <Button icon={paused ? tr('继续', 'Resume') : tr('暂停', 'Pause')} onClick={() => setPaused((v) => !v)}>
                {paused ? <Play size={14} /> : <Pause size={14} />}
              </Button>
              <Button disabled={entries.length === 0} onClick={() => setEntries([])}>
                {tr('清空', 'Clear')}
              </Button>
            </>
          ) : (
            <>
              <Button onClick={() => void load()}>{tr('重新读取', 'Reload')}</Button>
              <Button icon={tr('打开日志文件夹', 'Open log folder')} onClick={() => void attempt(() => tauriApi.openAppDir('logs'))}>
                <FolderOpen size={14} />
              </Button>
            </>
          )}
        </>
      }
    >
      {source === 'live' ? (
        live.length === 0 ? (
          <Empty
            title={running ? tr('还没有日志', 'No log entries yet') : tr('内核没有运行', 'The core is not running')}
            hint={running ? undefined : tr('以前的日志在「文件」里。', 'Earlier logs are under File.')}
          />
        ) : (
          <div className="scroll">
            {live.map((e) => (
              <div key={e.id} className="log">
                <span className="muted">{e.time}</span>
                <span style={{ color: colors[e.type] ?? 'var(--on-surface-variant)' }}>{names[e.type] ?? e.type}</span>
                <span>{e.payload}</span>
              </div>
            ))}
          </div>
        )
      ) : file.length === 0 ? (
        <Empty title={tr('日志文件是空的', 'The log file is empty')} />
      ) : (
        <div className="scroll">
          {file.map((l, i) => (
            <div key={i} className="log" style={{ display: 'block', color: /\bERROR\b|^Error/.test(l) ? 'var(--danger)' : undefined }}>
              {l}
            </div>
          ))}
        </div>
      )}
    </Page>
  );
}
