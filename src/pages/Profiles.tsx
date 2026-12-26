import { open, save } from '@tauri-apps/plugin-dialog';
import { useAtomValue } from 'jotai';
import { MoreHorizontal, Plus, RefreshCw } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { type MouseEvent, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { Button, Empty, Field, Menu, type MenuState, Modal, Page, Segmented, Switch, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { askConfirm, attempt, notify, profilesAtom, refreshAll } from '~/store/app';
import type { CompiledProfilePreview, ProfileMeta } from '~/types/ipc';
import { formatBytes, formatExpireDate, formatProfileSource, formatRelativeUpdate, quotaBarColor } from '~/utils/format';

export async function importFile(activate: boolean): Promise<ProfileMeta | undefined> {
  const filePath = await open({ multiple: false });
  if (typeof filePath !== 'string') return undefined;
  const name = filePath.split(/[/\\]/).pop()?.replace(/\.[^.]+$/, '') || 'config';
  return tauriApi.importLocalProfile({ name, filePath, activate });
}

function SubscriptionDialog({ profile, first, onClose }: { profile?: ProfileMeta; first: boolean; onClose: () => void }) {
  const { tr } = useI18n();
  const [source, setSource] = useState<'link' | 'text'>('link');
  const [name, setName] = useState(profile?.name ?? '');
  const [url, setUrl] = useState(profile?.url ?? '');
  const [text, setText] = useState('');
  const [through, setThrough] = useState(profile?.downloadProxy.mode === 'core');
  const [hours, setHours] = useState(String(profile?.updateIntervalHours ?? 24));
  const [auto, setAuto] = useState(profile?.autoUpdate ?? true);
  const [busy, setBusy] = useState(false);
  const link = profile ? profile.source === 'subscription' : source === 'link';

  const submit = async () => {
    const options = {
      name: name.trim() || url.match(/^https?:\/\/([^/:?#]+)/)?.[1] || tr('本地配置', 'Local profile'),
      url: url.trim(),
      downloadProxy: { mode: through ? ('core' as const) : ('direct' as const) },
      updateIntervalHours: Number.parseInt(hours, 10) || 24,
      autoUpdate: auto,
    };
    setBusy(true);
    const done = await attempt(
      () => {
        if (profile) return tauriApi.updateProfile(link ? { id: profile.id, ...options } : { id: profile.id, name: options.name });
        if (link) return tauriApi.createSubscriptionProfile({ ...options, activate: first });
        return tauriApi.importLocalProfile({ name: options.name, content: text, activate: first });
      },
      profile ? tr('已保存', 'Saved') : tr('配置已添加', 'Profile added'),
    );
    setBusy(false);
    refreshAll();
    if (done) onClose();
  };

  return (
    <Modal
      title={profile ? tr('修改配置信息', 'Edit profile') : tr('添加配置', 'Add a profile')}
      onClose={onClose}
      footer={
        <>
          <Button disabled={busy} onClick={onClose}>
            {tr('取消', 'Cancel')}
          </Button>
          <Button kind="primary" disabled={busy || (link ? !url.trim() : !profile && !text.trim())} onClick={() => void submit()}>
            {busy ? tr('请稍候…', 'Please wait…') : profile ? tr('保存', 'Save') : tr('添加', 'Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        {!profile && (
          <Segmented
            value={source}
            label={tr('来源', 'Source')}
            onChange={setSource}
            options={[
              { value: 'link', label: tr('订阅链接', 'Subscription link') },
              { value: 'text', label: tr('粘贴内容', 'Paste text') },
            ]}
          />
        )}
        {link && (
          <Field label={tr('链接', 'Link')}>
            <input className="input" placeholder="https://" value={url} onChange={(e) => setUrl(e.target.value)} />
          </Field>
        )}
        {!link && !profile && (
          <Field label={tr('内容，Clash、Xray、sing-box 格式会自动转换', 'Content; Clash, Xray and sing-box are converted')}>
            <textarea className="input" style={{ height: 220 }} value={text} onChange={(e) => setText(e.target.value)} />
          </Field>
        )}
        <Field label={tr('名称', 'Name')}>
          <input
            className="input"
            placeholder={link ? tr('不填就用网站名', 'Defaults to the site name') : tr('本地配置', 'Local profile')}
            value={name}
            onChange={(e) => setName(e.target.value)}
          />
        </Field>
        {link && (
          <>
            <div className="toggle">
              <span>{tr('自动更新', 'Update automatically')}</span>
              <span className="row">
                {auto && (
                  <>
                    <span className="muted">{tr('每', 'every')}</span>
                    <input
                      className="input num"
                      style={{ width: 64 }}
                      type="number"
                      min={1}
                      aria-label={tr('更新间隔（小时）', 'Interval in hours')}
                      value={hours}
                      onChange={(e) => setHours(e.target.value)}
                    />
                    <span className="muted">{tr('小时', 'hours')}</span>
                  </>
                )}
                <Switch checked={auto} label={tr('自动更新', 'Update automatically')} onChange={setAuto} />
              </span>
            </div>
            <div className="toggle">
              <span>{tr('通过当前代理下载', 'Download through the running proxy')}</span>
              <Switch checked={through} label={tr('通过当前代理下载', 'Download through the running proxy')} onChange={setThrough} />
            </div>
          </>
        )}
      </div>
    </Modal>
  );
}

function Editor({ profile, onClose }: { profile: ProfileMeta; onClose: () => void }) {
  const { tr } = useI18n();
  const [text, setText] = useState<string | null>(null);
  const [saved, setSaved] = useState('');
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    void attempt(() => tauriApi.readProfileYaml(profile.id)).then((yaml) => {
      if (yaml === undefined) return onClose();
      setText(yaml);
      setSaved(yaml);
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [profile.id]);
  const run = async (action: () => Promise<unknown>, done: string) => {
    setBusy(true);
    const ok = await attempt(async () => {
      await action();
      return true;
    }, done);
    setBusy(false);
    return ok;
  };
  const close = () =>
    text === null || text === saved
      ? onClose()
      : askConfirm({
          title: tr('放弃修改？', 'Discard changes?'),
          body: tr('修改还没有保存。', 'Your changes are not saved.'),
          action: tr('放弃', 'Discard'),
          run: onClose,
        });
  return (
    <Modal
      wide
      title={profile.name}
      onClose={close}
      footer={
        <>
          <Button disabled={busy || text === null} onClick={() => void run(() => tauriApi.validateProfileYaml(text ?? ''), tr('配置没有问题', 'The profile is valid'))}>
            {tr('检查', 'Check')}
          </Button>
          <Button
            kind="primary"
            disabled={busy || text === null || text === saved}
            onClick={async () => {
              if (await run(() => tauriApi.writeProfileYaml(profile.id, text ?? ''), tr('已保存', 'Saved'))) {
                refreshAll();
                onClose();
              }
            }}
          >
            {tr('保存', 'Save')}
          </Button>
        </>
      }
    >
      <textarea
        className="input"
        style={{ height: '62vh' }}
        spellCheck={false}
        aria-label={tr('配置内容', 'Profile content')}
        value={text ?? ''}
        onChange={(e) => setText(e.target.value)}
      />
    </Modal>
  );
}

function Preview({ preview, onClose }: { preview: CompiledProfilePreview; onClose: () => void }) {
  const { tr } = useI18n();
  return (
    <Modal wide title={tr('实际运行的配置', 'Configuration in use')} onClose={onClose}>
      <div className="stack">
        <p className="muted num">
          {tr(
            `${preview.outboundsCount} 个节点，${preview.groupsCount} 个策略组，${preview.rulesCount} 条规则，端口 ${preview.proxyPort}`,
            `${preview.outboundsCount} nodes, ${preview.groupsCount} groups, ${preview.rulesCount} rules, port ${preview.proxyPort}`,
          )}
          {preview.tunEnabled && tr('，TUN 已开', ', TUN on')}
        </p>
        <div className="code" style={{ maxHeight: '62vh' }}>
          {preview.yaml}
        </div>
      </div>
    </Modal>
  );
}

export function ProfilesPage() {
  const { tr, isZh } = useI18n();
  const profiles = useAtomValue(profilesAtom);
  const [busy, setBusy] = useState<string | null>(null);
  const [stage, setStage] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [settings, setSettings] = useState<ProfileMeta | null>(null);
  const [editing, setEditing] = useState<ProfileMeta | null>(null);
  const [preview, setPreview] = useState<CompiledProfilePreview | null>(null);
  const [menu, setMenu] = useState<MenuState | null>(null);

  useEffect(() => {
    let disposed = false;
    let stop: (() => void) | undefined;
    void tauriApi
      .onProfileProgress((e) => setStage(e.stage === 'done' || e.stage === 'error' ? null : e.stage))
      .then((u) => (disposed ? u() : (stop = u)), () => {});
    return () => {
      disposed = true;
      stop?.();
    };
  }, []);

  const run = async (id: string, action: () => Promise<unknown>, done?: string) => {
    setBusy(id);
    await attempt(action, done);
    setBusy(null);
    refreshAll();
  };
  const stageText =
    stage &&
    ({
      downloading: tr('正在下载…', 'Downloading…'),
      downloaded: tr('正在处理…', 'Processing…'),
      converting: tr('正在转换格式…', 'Converting…'),
      validating: tr('正在检查配置…', 'Checking…'),
      reloading: tr('正在应用…', 'Applying…'),
    }[stage] ??
      tr('正在处理…', 'Processing…'));

  const openMenu = (e: MouseEvent, p: ProfileMeta) =>
    setMenu({
      x: e.clientX,
      y: e.clientY,
      items: [
        { label: tr('编辑内容', 'Edit content'), run: () => setEditing(p) },
        {
          label: p.source === 'subscription' ? tr('修改名称和链接', 'Edit name and link') : tr('重命名', 'Rename'),
          run: () => setSettings(p),
        },
        {
          label: tr('查看实际运行的配置', 'View configuration in use'),
          run: async () => setPreview((await attempt(() => tauriApi.previewCompiledProfile(p.id))) ?? null),
        },
        { label: tr('复制一份', 'Duplicate'), run: () => run(p.id, () => tauriApi.duplicateProfile(p.id)) },
        {
          label: tr('导出', 'Export'),
          run: () =>
            attempt(async () => {
              const dest = await save({ defaultPath: `${p.name}.yaml` });
              if (!dest) return;
              await tauriApi.exportProfileYaml(p.id, dest);
              notify(tr('已导出', 'Exported'), 'success');
            }),
        },
        {
          label: tr('删除', 'Delete'),
          danger: true,
          run: () =>
            askConfirm({
              title: tr(`删除「${p.name}」？`, `Delete "${p.name}"?`),
              body: tr('删除后不能恢复。', 'This cannot be undone.'),
              action: tr('删除', 'Delete'),
              run: () => run(p.id, () => tauriApi.deleteProfile(p.id)),
            }),
        },
      ],
    });

  return (
    <Page
      title={tr('配置', 'Profiles')}
      tools={
        <>
          {stageText && <span className="muted">{stageText}</span>}
          <Button disabled={busy === 'file'} onClick={() => void run('file', () => importFile(profiles?.length === 0))}>
            {tr('打开文件', 'Open file')}
          </Button>
          <Button kind="primary" onClick={() => setAdding(true)}>
            <Plus size={15} />
            {tr('添加', 'Add')}
          </Button>
        </>
      }
    >
      {profiles?.length === 0 && (
        <Empty title={tr('还没有配置', 'No profiles yet')} hint={tr('添加订阅链接，或打开本地文件。', 'Add a subscription link or open a file.')} />
      )}
      {profiles?.map((p) => {
        const sub = p.subscriptionInfo;
        const used = sub ? sub.upload + sub.download : 0;
        const percent = sub?.total ? Math.min(100, (used / sub.total) * 100) : 0;
        return (
          <div key={p.id} className={`card profile ${p.active ? 'on' : ''}`}>
            <button
              type="button"
              role="radio"
              className="radio"
              aria-checked={p.active}
              aria-label={tr(`使用 ${p.name}`, `Use ${p.name}`)}
              disabled={busy !== null}
              onClick={() => !p.active && void run(p.id, () => tauriApi.activateProfile(p.id), tr('已切换配置', 'Profile switched'))}
            />
            <div className="clip">
              <b className="clip" title={p.name}>
                {p.name}
              </b>
              <small className="clip">
                {formatProfileSource(p.source, isZh)} · {formatRelativeUpdate(p.updatedAt, isZh)}
              </small>
            </div>
            {sub && sub.total > 0 ? (
              <div className="num">
                <small>
                  {formatBytes(used)} / {formatBytes(sub.total)}
                </small>
                <div className="bar" style={{ margin: '4px 0' }}>
                  <i style={{ width: `${percent}%`, background: quotaBarColor(percent) }} />
                </div>
                <small>{formatExpireDate(sub.expire, isZh)}</small>
              </div>
            ) : (
              <span />
            )}
            <div className="row" style={{ justifyContent: 'flex-end' }}>
              {p.active ? (
                <Tag tone="accent">{tr('使用中', 'In use')}</Tag>
              ) : (
                <Button
                  small
                  disabled={busy !== null}
                  onClick={() => void run(p.id, () => tauriApi.activateProfile(p.id), tr('已切换配置', 'Profile switched'))}
                >
                  {tr('使用', 'Use')}
                </Button>
              )}
              {p.source === 'subscription' && (
                <Button
                  small
                  icon={tr('更新订阅', 'Update')}
                  disabled={busy !== null}
                  onClick={() => void run(p.id, () => tauriApi.refreshProfileSubscription(p.id), tr('订阅已更新', 'Subscription updated'))}
                >
                  <RefreshCw size={13} />
                </Button>
              )}
              <Button kind="quiet" small icon={tr('更多', 'More')} onClick={(e) => openMenu(e, p)}>
                <MoreHorizontal size={16} />
              </Button>
            </div>
          </div>
        );
      })}
      <Menu menu={menu} onClose={() => setMenu(null)} />
      <AnimatePresence>
      {(adding || settings) && (
        <SubscriptionDialog
          key="settings"
          profile={settings ?? undefined}
          first={profiles?.length === 0}
          onClose={() => {
            setAdding(false);
            setSettings(null);
          }}
        />
      )}
      {editing && <Editor key="editor" profile={editing} onClose={() => setEditing(null)} />}
      {preview && <Preview key="preview" preview={preview} onClose={() => setPreview(null)} />}
      </AnimatePresence>
    </Page>
  );
}
