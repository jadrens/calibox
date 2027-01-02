import { useAtomValue } from 'jotai';
import { Copy, Download, Eye, FilePen, ListPlus, MoreHorizontal, Pencil, Plus, RefreshCw, Trash2 } from 'lucide-react';
import { AnimatePresence } from 'motion/react';
import { type MouseEvent, useEffect, useState } from 'react';
import { tauriApi } from '~/api/tauri';
import { AddNodesDialog } from '~/components/AddNodes';
import { Button, Empty, Field, Loading, Menu, type MenuState, Modal, Page, Segmented, Switch, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { askConfirm, attempt, notify, profilesAtom, refreshAll } from '~/store/app';
import type { CompiledProfilePreview, ProfileMeta } from '~/types/ipc';
import { formatBytes, formatExpireDate, formatProfileSource, formatRelativeUpdate, isPlaintextHttpUrl, quotaBarColor } from '~/utils/format';

export async function importFile(activate: boolean): Promise<ProfileMeta | undefined> {
  const profile = await tauriApi.importLocalProfileFromDialog(activate);
  return profile ?? undefined;
}

function SubscriptionDialog({ profile, first, onClose }: { profile?: ProfileMeta; first: boolean; onClose: () => void }) {
  const { t } = useI18n();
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
      name: name.trim() || url.match(/^https?:\/\/([^/:?#]+)/)?.[1] || t('Local profile'),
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
      profile ? t('Saved') : t('Profile added'),
    );
    setBusy(false);
    refreshAll();
    if (done) onClose();
  };

  return (
    <Modal
      title={profile ? t('Edit profile') : t('Add a profile')}
      onClose={onClose}
      footer={
        <>
          <Button disabled={busy} onClick={onClose}>
            {t('Cancel')}
          </Button>
          <Button kind="primary" busy={busy} disabled={link ? !url.trim() : !profile && !text.trim()} onClick={() => void submit()}>
            {busy ? t('Please wait…') : profile ? t('Save') : t('Add')}
          </Button>
        </>
      }
    >
      <div className="stack">
        {!profile && (
          <Segmented
            value={source}
            label={t('Source')}
            onChange={setSource}
            options={[
              { value: 'link', label: t('Subscription link') },
              { value: 'text', label: t('Paste text') },
            ]}
          />
        )}
        {link && (
          <Field label={t('Link')}>
            <input className="input" placeholder="https://" value={url} onChange={(e) => setUrl(e.target.value)} />
            {isPlaintextHttpUrl(url) && (
              <small style={{ color: 'var(--warning)' }}>
                {t('This link uses HTTP instead of HTTPS. Use HTTPS when available.')}
              </small>
            )}
          </Field>
        )}
        {!link && !profile && (
          <Field label={t('Content; share links, Clash, Xray and sing-box are converted')}>
            <textarea className="input" style={{ height: 220 }} value={text} onChange={(e) => setText(e.target.value)} />
          </Field>
        )}
        <Field label={t('Name')}>
          <input
            className="input"
            placeholder={link ? t('Defaults to the site name') : t('Local profile')}
            value={name}
            onChange={(e) => setName(e.target.value)}
          />
        </Field>
        {link && (
          <>
            <div className="toggle">
              <span>{t('Update automatically')}</span>
              <span className="row">
                {auto && (
                  <>
                    <span className="muted">{t('every')}</span>
                    <input
                      className="input num"
                      style={{ width: 64 }}
                      type="number"
                      min={1}
                      aria-label={t('Interval in hours')}
                      value={hours}
                      onChange={(e) => setHours(e.target.value)}
                    />
                    <span className="muted">{t('hours')}</span>
                  </>
                )}
                <Switch checked={auto} label={t('Update automatically')} onChange={setAuto} />
              </span>
            </div>
            <div className="toggle">
              <span>{t('Download through the running proxy')}</span>
              <Switch checked={through} label={t('Download through the running proxy')} onChange={setThrough} />
            </div>
          </>
        )}
      </div>
    </Modal>
  );
}

function Editor({ profile, onClose }: { profile: ProfileMeta; onClose: () => void }) {
  const { t } = useI18n();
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
          title: t('Discard changes?'),
          body: t('Your changes are not saved.'),
          action: t('Discard'),
          run: onClose,
        });
  return (
    <Modal
      wide
      title={profile.name}
      onClose={close}
      footer={
        <>
          <Button disabled={busy || text === null} onClick={() => void run(() => tauriApi.validateProfileYaml(text ?? ''), t('The profile is valid'))}>
            {t('Validate')}
          </Button>
          <Button
            kind="primary"
            disabled={busy || text === null || text === saved}
            onClick={async () => {
              if (await run(() => tauriApi.writeProfileYaml(profile.id, text ?? ''), t('Saved'))) {
                refreshAll();
                onClose();
              }
            }}
          >
            {t('Save')}
          </Button>
        </>
      }
    >
      <textarea
        className="input"
        style={{ height: '62vh' }}
        spellCheck={false}
        aria-label={t('Profile content')}
        value={text ?? ''}
        onChange={(e) => setText(e.target.value)}
      />
    </Modal>
  );
}

function Preview({ preview, onClose }: { preview: CompiledProfilePreview; onClose: () => void }) {
  const { t } = useI18n();
  return (
    <Modal wide title={t('Configuration in use')} onClose={onClose}>
      <div className="stack">
        <p className="muted num">
          {t('{0} nodes, {1} groups, {2} rules, port {3}', preview.outboundsCount, preview.groupsCount, preview.rulesCount, preview.proxyPort)}
          {preview.tunEnabled && t(', TUN on')}
        </p>
        <div className="code" style={{ maxHeight: '62vh' }}>
          {preview.yaml}
        </div>
      </div>
    </Modal>
  );
}

export function ProfilesPage() {
  const { t } = useI18n();
  const profiles = useAtomValue(profilesAtom);
  const [busy, setBusy] = useState<string | null>(null);
  const [stage, setStage] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [settings, setSettings] = useState<ProfileMeta | null>(null);
  const [editing, setEditing] = useState<ProfileMeta | null>(null);
  const [addingNodes, setAddingNodes] = useState<ProfileMeta | null>(null);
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
      downloading: t('Downloading…'),
      downloaded: t('Processing…'),
      converting: t('Converting…'),
      validating: t('Checking the profile…'),
      reloading: t('Applying…'),
    }[stage] ??
      t('Processing…'));

  const openMenu = (e: MouseEvent, p: ProfileMeta) =>
    setMenu({
      x: e.clientX,
      y: e.clientY,
      title: p.name,
      items: [
        { label: t('Add nodes from links'), icon: ListPlus, run: () => setAddingNodes(p) },
        { label: t('Edit content'), icon: FilePen, run: () => setEditing(p) },
        {
          label: p.source === 'subscription' ? t('Edit name and link') : t('Rename'),
          icon: Pencil,
          run: () => setSettings(p),
        },
        {
          apart: true,
          label: t('View configuration in use'),
          icon: Eye,
          run: async () => setPreview((await attempt(() => tauriApi.previewCompiledProfile(p.id))) ?? null),
        },
        { label: t('Duplicate'), icon: Copy, run: () => run(p.id, () => tauriApi.duplicateProfile(p.id)) },
        {
          label: t('Export'),
          icon: Download,
          run: () =>
            attempt(async () => {
              if (await tauriApi.exportProfileYaml(p.id)) {
                notify(t('Exported'), 'success');
              }
            }),
        },
        {
          apart: true,
          label: t('Delete'),
          icon: Trash2,
          danger: true,
          run: () =>
            askConfirm({
              title: t('Delete "{0}"?', p.name),
              body: t('This cannot be undone.'),
              action: t('Delete'),
              run: () => run(p.id, () => tauriApi.deleteProfile(p.id)),
            }),
        },
      ],
    });

  return (
    <Page
      title={t('Profiles')}
      tools={
        <>
          {stageText && <span className="muted">{stageText}</span>}
          <Button busy={busy === 'file'} onClick={() => void run('file', () => importFile(profiles?.length === 0))}>
            {t('Open file')}
          </Button>
          <Button kind="primary" onClick={() => setAdding(true)}>
            <Plus size={15} />
            {t('Add')}
          </Button>
        </>
      }
    >
      {!profiles && <Loading rows={3} tall />}
      {profiles?.length === 0 && (
        <Empty title={t('No profiles yet')} hint={t('Add a subscription link or open a file.')} />
      )}
      {profiles?.map((p) => {
        const sub = p.subscriptionInfo;
        const used = sub ? sub.upload + sub.download : 0;
        const percent = sub?.total ? Math.min(100, (used / sub.total) * 100) : 0;
        return (
          <div
            key={p.id}
            className={`card profile ${p.active ? 'on' : ''}`}
            onContextMenu={(e) => {
              e.preventDefault();
              openMenu(e, p);
            }}
          >
            <button
              type="button"
              role="radio"
              className="radio"
              aria-checked={p.active}
              aria-label={t('Use {0}', p.name)}
              disabled={busy !== null}
              onClick={() => !p.active && void run(`use ${p.id}`, () => tauriApi.activateProfile(p.id), t('Profile switched'))}
            />
            <div className="clip">
              <b className="clip" title={p.name}>
                {p.name}
              </b>
              <small className="clip">
                {formatProfileSource(p.source, t)} · {formatRelativeUpdate(p.updatedAt, t)}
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
                <small>{formatExpireDate(sub.expire, t)}</small>
              </div>
            ) : (
              <span />
            )}
            <div className="row" style={{ justifyContent: 'flex-end' }}>
              {p.source === 'subscription' && isPlaintextHttpUrl(p.url) && (
                <Tag tone="warning">{t('Unencrypted HTTP')}</Tag>
              )}
              {p.active ? (
                <Tag tone="accent">{t('In use')}</Tag>
              ) : (
                <Button
                  small
                  busy={busy === `use ${p.id}`}
                  disabled={busy !== null}
                  onClick={() => void run(`use ${p.id}`, () => tauriApi.activateProfile(p.id), t('Profile switched'))}
                >
                  {t('Use')}
                </Button>
              )}
              {p.source === 'subscription' && (
                <Button
                  small
                  icon={t('Update subscription')}
                  busy={busy === `update ${p.id}`}
                  disabled={busy !== null}
                  onClick={() => void run(`update ${p.id}`, () => tauriApi.refreshProfileSubscription(p.id), t('Subscription updated'))}
                >
                  <RefreshCw size={13} />
                </Button>
              )}
              <Button kind="quiet" small icon={t('More')} onClick={(e) => openMenu(e, p)}>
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
      {addingNodes && <AddNodesDialog key="nodes" profile={addingNodes} onClose={() => setAddingNodes(null)} />}
      {preview && <Preview key="preview" preview={preview} onClose={() => setPreview(null)} />}
      </AnimatePresence>
    </Page>
  );
}
