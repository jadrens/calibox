import { useAtom, useSetAtom } from 'jotai';
import { FolderOpen, Pause, Play } from 'lucide-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { Button, Empty, Page, SearchBox, Segmented, Select } from '~/components/ui';
import { useI18n } from '~/i18n';
import { attempt, logEntriesAtom, logGapNoticeAtom, logLevelAtom, logLiveActiveAtom, logPausedAtom } from '~/store/app';

export function LogsPage() {
  const { t } = useI18n();
  const { running } = useCore();
  const [entries, setEntries] = useAtom(logEntriesAtom);
  const [level, setLevel] = useAtom(logLevelAtom);
  const [paused, setPaused] = useAtom(logPausedAtom);
  const setLiveActive = useSetAtom(logLiveActiveAtom);
  const [gapNotice, setGapNotice] = useAtom(logGapNoticeAtom);
  const [source, setSource] = useState<'live' | 'file'>(running ? 'live' : 'file');
  const [lines, setLines] = useState<string[]>([]);
  const [search, setSearch] = useState('');

  useEffect(() => {
    setLiveActive(source === 'live');
  }, [source, setLiveActive]);
  useEffect(() => () => setLiveActive(true), [setLiveActive]);

  const load = useCallback(async () => {
    const res = await attempt(() => tauriApi.readCoreLogTail(500));
    setLines([...(res?.lines ?? [])].reverse());
  }, []);
  useEffect(() => {
    if (source === 'file') void load();
  }, [source, load]);
  useRefresh(load);

  const q = search.trim().toLowerCase();
  const live = useMemo(
    () => (q ? entries.filter((e) => e.type.toLowerCase().includes(q) || e.payload.toLowerCase().includes(q)) : entries),
    [entries, q],
  );
  const file = useMemo(
    () => (q ? lines.filter((l) => l.toLowerCase().includes(q)) : lines),
    [lines, q],
  );
  const names: Record<string, string> = {
    debug: t('DEBUG'),
    info: t('INFO'),
    warning: t('WARN'),
    warn: t('WARN'),
    error: t('ERROR'),
  };
  const colors: Record<string, string> = { error: 'var(--danger)', warning: 'var(--warning)', warn: 'var(--warning)' };

  return (
    <Page
      fill
      title={t('Logs')}
      tools={
        <>
          <Segmented
            value={source}
            label={t('Source')}
            onChange={setSource}
            options={[
              { value: 'live', label: t('Live') },
              { value: 'file', label: t('File') },
            ]}
          />
          <SearchBox value={search} placeholder={t('Search logs')} onChange={setSearch} />
          {source === 'live' ? (
            <>
              <Select
                label={t('Level')}
                value={level}
                onChange={setLevel}
                options={[
                  { value: 'debug', label: t('All') },
                  { value: 'info', label: t('Info and up') },
                  { value: 'warning', label: t('Warnings and up') },
                  { value: 'error', label: t('Errors only') },
                ]}
              />
              <Button icon={paused ? t('Resume') : t('Pause')} onClick={() => setPaused((v) => !v)}>
                {paused ? <Play size={14} /> : <Pause size={14} />}
              </Button>
              <Button disabled={entries.length === 0} onClick={() => setEntries([])}>
                {t('Clear')}
              </Button>
            </>
          ) : (
            <>
              <Button onClick={() => void load()}>{t('Reload')}</Button>
              <Button icon={t('Open log folder')} onClick={() => void attempt(() => tauriApi.openAppDir('logs'))}>
                <FolderOpen size={14} />
              </Button>
            </>
          )}
        </>
      }
    >
      {source === 'live' && gapNotice && (
        <div className="notice" style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '8px 14px', marginBottom: 8 }}>
          <span className="grow muted">{t('Some logs while hidden or away may have been missed; earlier entries are in File.')}</span>
          <Button small onClick={() => { setGapNotice(false); setSource('file'); }}>{t('File')}</Button>
          <Button small kind="quiet" onClick={() => setGapNotice(false)}>{t('Close')}</Button>
        </div>
      )}
      {source === 'live' ? (
        live.length === 0 ? (
          <Empty
            title={running ? t('No log entries yet') : t('The core is not running')}
            hint={running ? undefined : t('Earlier logs are under File.')}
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
        <Empty title={t('The log file is empty')} />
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
