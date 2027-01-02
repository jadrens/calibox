import { useAtom, useAtomValue, useSetAtom } from 'jotai';
import {
  Archive,
  Cloud,
  Cpu,
  FolderOpen,
  Globe,
  HardDrive,
  HeartPulse,
  Keyboard,
  KeyRound,
  Languages,
  LayoutGrid,
  Leaf,
  type LucideIcon,
  Network,
  Package,
  Palette,
  PanelBottomClose,
  Plus,
  Power,
  RotateCcw,
  Route,
  SlidersHorizontal,
  Trash2,
  Unplug,
  Waypoints,
} from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { useCoreRelease } from '~/app/useCoreRelease';
import { useSettings } from '~/app/useSettings';
import { NodeDisplay } from '~/components/NodeDisplay';
import { Button, Field, KeyValue, Page, Segmented, Select, SettingRow, Switch, TabPanel, Tabs, Tag } from '~/components/ui';
import { LANGUAGES, useI18n } from '~/i18n';
import { apiConfigAtom, appSettingsAtom, askConfirm, attempt, coreUpdateAtom, notify, platformInfoAtom, refreshAll, settingsSectionAtom, tunStatusAtom } from '~/store/app';
import { ACCENT_PRESETS, normalizeHexColor } from '~/styles/palette';
import type { RuntimeOverrideItem } from '~/types/calibox';
import type {
  BackupRestoreResult,
  CloseAction,
  NetworkEnvironment,
  NetworkSwitchRule,
  ResourceFileInfo,
  ThemeMode,
  WebDavSnapshotInfo,
} from '~/types/ipc';
import { formatBytes, isPublicPlaintextHttpUrl } from '~/utils/format';

function TextSetting({ value, placeholder, label, width = 260, type, onSave }: {
  value: string;
  placeholder?: string;
  label: string;
  width?: number;
  type?: string;
  onSave: (next: string) => void;
}) {
  const [text, setText] = useState(value);
  useEffect(() => setText(value), [value]);
  return (
    <input
      className="input"
      style={{ width }}
      type={type}
      aria-label={label}
      placeholder={placeholder}
      value={text}
      onChange={(e) => setText(e.target.value)}
      onBlur={() => text !== value && onSave(text.trim())}
      onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()}
    />
  );
}

function General() {
  const { t, lang } = useI18n();
  const { settings, update } = useSettings();
  const [autostart, setAutostart] = useState(false);
  useEffect(() => void tauriApi.isAutostartEnabled().then(setAutostart, () => {}), []);
  const closing: Record<CloseAction, [string, string, LucideIcon]> = {
    light: [t('Light mode'), t('The window is unloaded to free memory. Tray and core keep working.'), Leaf],
    detach: [
      t('Detached mode'),
      t('The app quits and the core keeps running. Opening the app again reconnects. Subscriptions are not updated meanwhile.'),
      Unplug,
    ],
    hide: [t('Hide to tray'), t('Opens fastest, but the window stays in memory.'), PanelBottomClose],
    quit: [t('Quit and stop the core'), t('The proxy stops too.'), Power],
  };
  const folders = [
    ['profiles', t('Profiles')],
    ['config', t('Settings')],
    ['work', t('Data')],
    ['logs', t('Logs')],
  ] as const;

  return (
    <div className="narrow">
      <section className="section">
      <SettingRow label={t('Language')}>
        <Languages size={18} aria-hidden="true" />
        <Select
          value={settings.language === 'system' ? 'system' : lang}
          label={t('Language')}
          onChange={(language) => void update({ language })}
          options={[{ value: 'system', label: t('Follow system') }, ...LANGUAGES.map(({ id, name }) => ({ value: id, label: name }))]}
        />
      </SettingRow>
      <SettingRow label={t('When the window is closed')} hint={closing[settings.closeAction]?.[1]}>
        <Select
          label={t('When the window is closed')}
          value={settings.closeAction}
          onChange={(closeAction) => void update({ closeAction })}
          options={Object.entries(closing).map(([key, [name, , icon]]) => ({ value: key as CloseAction, label: name, icon }))}
        />
      </SettingRow>
      <SettingRow label={t('Open at login')} hint={t('Starts in the tray without opening the window.')}>
        <Switch
          checked={autostart}
          label={t('Open at login')}
          onChange={(v) => void attempt(async () => setAutostart(await tauriApi.setAutostartEnabled(v)))}
        />
      </SettingRow>
      <SettingRow label={t('Start the core when the app opens')}>
        <Switch
          checked={settings.startCoreOnLaunch}
          label={t('Start the core when the app opens')}
          onChange={(v) => void update({ startCoreOnLaunch: v })}
        />
      </SettingRow>
      <SettingRow label={t('Update subscriptions automatically')}>
        <Switch
          checked={settings.autoUpdateProfiles}
          label={t('Update subscriptions automatically')}
          onChange={(v) => void update({ autoUpdateProfiles: v })}
        />
      </SettingRow>
      <SettingRow label={t('Convert other profile formats')} hint="Clash, Xray, sing-box">
        <Switch
          checked={settings.autoConvertClashProfiles}
          label={t('Convert other profile formats')}
          onChange={(v) => void update({ autoConvertClashProfiles: v })}
        />
      </SettingRow>
      <SettingRow label={t('Open a folder')}>
        {folders.map(([id, name]) => (
          <Button key={id} small onClick={() => void attempt(() => tauriApi.openAppDir(id))}>
            <FolderOpen size={14} />
            {name}
          </Button>
        ))}
      </SettingRow>
      </section>
    </div>
  );
}

function NetworkSettings() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const { tun, busy, authorize, canAuthorize } = useCore();
  const setTun = useSetAtom(tunStatusAtom);
  const windows = useAtomValue(platformInfoAtom)?.platform === 'windows';
  const over = settings.configOverrides;
  const setOver = (patch: Partial<typeof over>) => void update({ configOverrides: { ...over, ...patch } });
  const [pac, setPac] = useState(settings.pacScript ?? '');
  const [before, setBefore] = useState(over.prependRules.join('\n'));
  const [after, setAfter] = useState(over.appendRules.join('\n'));
  useEffect(() => {
    setBefore(over.prependRules.join('\n'));
    setAfter(over.appendRules.join('\n'));
  }, [over]);
  const lines = (text: string) =>
    text
      .split('\n')
      .map((s) => s.trim())
      .filter(Boolean);

  return (
    <div className="narrow">
      <section className="section">
        <h2>
          <Globe size={17} aria-hidden="true" />
          {t('System proxy')}
        </h2>
        <SettingRow label={t('Proxy mode')} hint={t('Detached mode only supports address and port and switches by itself.')}>
          <Segmented
            value={settings.systemProxyMode === 'pac' ? 'pac' : 'manual'}
            label={t('Proxy mode')}
            onChange={(systemProxyMode) => void update({ systemProxyMode })}
            options={[
              { value: 'manual', label: t('Address and port') },
              { value: 'pac', label: t('PAC script') },
            ]}
          />
        </SettingRow>
        <SettingRow
          label={t('Allow LAN')}
          hint={t('Let other devices on the local network connect to the proxy ports.')}
        >
          <Switch
            checked={settings.allowLan}
            label={t('Allow LAN')}
            onChange={(allowLan) => void update({ allowLan })}
          />
        </SettingRow>
        <SettingRow
          label={t('Protect the core API')}
          hint={t('Only this computer can reach it, with a password that the app chose. Turn off to use the address, password and web panel of the profile.')}
        >
          <Switch
            checked={settings.protectApi}
            label={t('Protect the core API')}
            onChange={(protectApi) => void update({ protectApi })}
          />
        </SettingRow>
        <SettingRow label={t('Addresses that skip the proxy')}>
          <TextSetting
            width={360}
            label={t('Addresses that skip the proxy')}
            value={settings.systemProxyBypass}
            onSave={(systemProxyBypass) => void update({ systemProxyBypass })}
          />
        </SettingRow>
        {settings.systemProxyMode === 'pac' && (
          <div style={{ paddingTop: 12 }}>
            <Field label={t('PAC script; leave empty for the default')}>
              <textarea
                className="input"
                value={pac}
                onChange={(e) => setPac(e.target.value)}
                onBlur={() => pac !== (settings.pacScript ?? '') && void update({ pacScript: pac.trim() ? pac : null })}
              />
            </Field>
          </div>
        )}
      </section>
      <section className="section">
        <h2>
          <Waypoints size={17} aria-hidden="true" />
          TUN
        </h2>
        <SettingRow
          label={t('Permission')}
          hint={
            windows && tun.capabilities.includes('service-outdated')
              ? t('The core was updated and needs approval again.')
              : tun.privilegeReady
                ? t('Authorized. TUN is ready to use.')
                : t('Approve once to use TUN.')
          }
        >
          {windows && tun.serviceInstalled && (
            <Button
              kind="danger"
              disabled={busy}
              onClick={() =>
                askConfirm({
                  title: t('Remove the background service?'),
                  body: t('TUN will need approval again.'),
                  action: t('Remove'),
                  run: () => attempt(async () => setTun(await tauriApi.removeTunService()), t('Removed')),
                })
              }
            >
              {t('Remove service')}
            </Button>
          )}
          {canAuthorize && (
            <Button kind={tun.privilegeReady ? undefined : 'primary'} disabled={busy} onClick={() => void authorize()}>
              {tun.privilegeReady ? t('Authorize again') : t('Authorize')}
            </Button>
          )}
        </SettingRow>
        <SettingRow label={t('Network stack')}>
          <Select
            label={t('Network stack')}
            value={windows ? 'smoltcp' : (over.tunStack ?? 'mixed')}
            disabled={windows}
            onChange={(tunStack) => setOver({ tunStack })}
            options={['mixed', 'system', 'smoltcp'].map((value) => ({ value, label: value }))}
          />
        </SettingRow>
        <SettingRow label={t('Adapter name')}>
          <TextSetting
            width={150}
            label={t('Adapter name')}
            placeholder={t('From profile')}
            value={over.tunDevice ?? ''}
            onSave={(v) => setOver({ tunDevice: v || null })}
          />
        </SettingRow>
        <SettingRow label="MTU">
          <TextSetting
            width={150}
            type="number"
            label="MTU"
            placeholder={t('From profile')}
            value={over.tunMtu ? String(over.tunMtu) : ''}
            onSave={(v) => setOver({ tunMtu: Number.parseInt(v, 10) || null })}
          />
        </SettingRow>
      </section>
      <section className="section">
        <h2>
          <Route size={17} aria-hidden="true" />
          {t('Extra rules')}
        </h2>
        <p className="muted" style={{ margin: '4px 0 10px' }}>
          {t('One per line. They apply to every profile.')}
        </p>
        <div className="pair">
          <Field label={t('Before all rules')}>
            <textarea className="input" value={before} onChange={(e) => setBefore(e.target.value)} />
          </Field>
          <Field label={t('After all rules')}>
            <textarea className="input" value={after} onChange={(e) => setAfter(e.target.value)} />
          </Field>
        </div>
        <Button
          style={{ marginTop: 10 }}
          disabled={before === over.prependRules.join('\n') && after === over.appendRules.join('\n')}
          onClick={() =>
            void update({ configOverrides: { ...over, prependRules: lines(before), appendRules: lines(after) } }, t('Saved'))
          }
        >
          {t('Save rules')}
        </Button>
      </section>
      <NetworkHealthAndSwitching />
    </div>
  );
}

const EMPTY_NET_RULE: Omit<NetworkSwitchRule, 'id'> = {
  name: '',
  enabled: true,
  transport: 'any',
  cidr: '',
  gateway: '',
  ssid: '',
  fingerprint: '',
  targetKind: 'group',
  targetName: '',
  choice: 'DIRECT',
  fallbackChoice: '',
};

function NetworkHealthAndSwitching() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const [env, setEnv] = useState<NetworkEnvironment | null>(null);
  const [adding, setAdding] = useState(false);
  const [draft, setDraft] = useState(EMPTY_NET_RULE);

  const loadEnv = useCallback(() => {
    void tauriApi.getNetworkEnvironment().then(setEnv, () => {});
  }, []);
  useEffect(() => {
    loadEnv();
  }, [loadEnv]);
  useRefresh(loadEnv);

  const rules = settings.networkSwitchRules ?? [];
  const envSummary = env
    ? [env.transport, env.subnetCidr ?? env.localIp, env.gateway, env.fingerprint]
        .filter(Boolean)
        .join(' · ')
    : '—';

  const fillCurrentNetwork = () => {
    if (!env || env.transport === 'offline') return;
    setDraft((prev) => ({
      ...prev,
      name: prev.name || env.subnetCidr || env.fingerprint,
      transport: env.transport === 'other' ? 'any' : env.transport,
      cidr: env.subnetCidr ?? '',
      gateway: env.gateway ?? '',
      ssid: env.interfaceName ?? prev.ssid,
      fingerprint: env.fingerprint,
    }));
  };

  const hasDraftCondition =
    draft.transport !== 'any' ||
    Boolean(draft.cidr.trim()) ||
    Boolean(draft.gateway.trim()) ||
    Boolean(draft.ssid.trim()) ||
    Boolean(draft.fingerprint.trim());

  const addRule = async () => {
    const targetName = draft.targetName.trim();
    const choice = draft.choice.trim();
    if (!hasDraftCondition || !targetName || !choice) return;
    const nextRule: NetworkSwitchRule = {
      id: `${Date.now()}-${Math.random().toString(16).slice(2, 6)}`,
      name: draft.name.trim() || targetName,
      enabled: true,
      transport: draft.transport,
      cidr: draft.cidr.trim(),
      gateway: draft.gateway.trim(),
      ssid: draft.ssid.trim(),
      fingerprint: draft.fingerprint.trim(),
      targetKind: draft.targetKind,
      targetName,
      choice,
      fallbackChoice: draft.fallbackChoice.trim(),
    };
    await update({ networkSwitchRules: [...rules, nextRule] }, t('Rule added'));
    setDraft(EMPTY_NET_RULE);
    setAdding(false);
  };

  return (
    <>
      <section className="section">
        <h2>
          <HeartPulse size={17} aria-hidden="true" />
          {t('Node health & background probe')}
        </h2>
        <SettingRow label={t('Current network')} hint={envSummary}>
          <Button
            small
            onClick={() =>
              void attempt(async () => {
                await tauriApi.clearNodeHealth();
                refreshAll();
              }, t('Health history cleared'))
            }
          >
            {t('Clear health history')}
          </Button>
        </SettingRow>
        <SettingRow
          label={t('Automatic background latency probe')}
          hint={t('Optional. Periodically measures active groups and isolates stability scores by network fingerprint.')}
        >
          <Switch
            checked={settings.autoBackgroundProbe}
            label={t('Automatic background latency probe')}
            onChange={(autoBackgroundProbe) => void update({ autoBackgroundProbe })}
          />
        </SettingRow>
        <SettingRow label={t('Background probe interval')}>
          <Select
            label={t('Background probe interval')}
            value={String(settings.backgroundProbeIntervalMins || 15)}
            disabled={!settings.autoBackgroundProbe}
            onChange={(v) => void update({ backgroundProbeIntervalMins: Number(v) })}
            options={[5, 15, 30, 60].map((mins) => ({
              value: String(mins),
              label: t('{0} min', mins),
            }))}
          />
        </SettingRow>
      </section>
      <section className="section">
        <div className="subhead">
          {t('Network-aware switching')}
          <Button small onClick={() => setAdding((v) => !v)}>
            <Plus size={13} />
            {t('Add network rule')}
          </Button>
        </div>
        <p className="muted" style={{ margin: '4px 0 10px' }}>
          {t('Automatically switches a proxy group or front hop when joining or leaving a matching network.')}
        </p>
        {adding && (
          <div className="stack" style={{ marginBottom: 14 }}>
            <div className="row wrap">
              <Button small onClick={fillCurrentNetwork}>
                {t('Use current network')}
              </Button>
            </div>
            <div className="pair">
              <Field label={t('Name')}>
                <input
                  className="input"
                  value={draft.name}
                  placeholder="Home Wi-Fi"
                  onChange={(e) => setDraft({ ...draft, name: e.target.value })}
                />
              </Field>
              <Field label={t('Network type')}>
                <Select
                  label={t('Network type')}
                  value={draft.transport}
                  onChange={(transport) => setDraft({ ...draft, transport })}
                  options={[
                    { value: 'any', label: t('Any network') },
                    { value: 'wifi', label: 'Wi-Fi' },
                    { value: 'ethernet', label: 'Ethernet' },
                    { value: 'cellular', label: t('Cellular') },
                  ]}
                />
              </Field>
            </div>
            <div className="pair">
              <Field label={t('Subnet CIDR (optional)')}>
                <input
                  className="input"
                  value={draft.cidr}
                  placeholder="192.168.1.0/24"
                  onChange={(e) => setDraft({ ...draft, cidr: e.target.value })}
                />
              </Field>
              <Field label={t('Gateway IP (optional)')}>
                <input
                  className="input"
                  value={draft.gateway}
                  placeholder="192.168.1.1"
                  onChange={(e) => setDraft({ ...draft, gateway: e.target.value })}
                />
              </Field>
            </div>
            <div className="pair">
              <Field label={t('Interface / SSID (optional)')}>
                <input
                  className="input"
                  value={draft.ssid}
                  placeholder="wlan0"
                  onChange={(e) => setDraft({ ...draft, ssid: e.target.value })}
                />
              </Field>
              <Field label={t('Network fingerprint (optional)')}>
                <input
                  className="input"
                  value={draft.fingerprint}
                  placeholder="wifi:a1b2c3d4e5"
                  onChange={(e) => setDraft({ ...draft, fingerprint: e.target.value })}
                />
              </Field>
            </div>
            <div className="pair">
              <Field label={t('Target type')}>
                <Select
                  label={t('Target type')}
                  value={draft.targetKind}
                  onChange={(targetKind) => setDraft({ ...draft, targetKind })}
                  options={[
                    { value: 'group', label: t('Proxy group') },
                    { value: 'dialer', label: t('Front hop') },
                  ]}
                />
              </Field>
              <Field label={t('Group or hop name')}>
                <input
                  className="input"
                  value={draft.targetName}
                  placeholder="Proxy"
                  onChange={(e) => setDraft({ ...draft, targetName: e.target.value })}
                />
              </Field>
            </div>
            <div className="pair">
              <Field label={t('Switch to node')}>
                <input
                  className="input"
                  value={draft.choice}
                  placeholder="DIRECT"
                  onChange={(e) => setDraft({ ...draft, choice: e.target.value })}
                />
              </Field>
              <Field label={t('Fallback when leaving (optional)')}>
                <input
                  className="input"
                  value={draft.fallbackChoice}
                  placeholder="Auto"
                  onChange={(e) => setDraft({ ...draft, fallbackChoice: e.target.value })}
                />
              </Field>
            </div>
            <div className="row">
              <Button
                kind="primary"
                disabled={!hasDraftCondition || !draft.targetName.trim() || !draft.choice.trim()}
                onClick={() => void addRule()}
              >
                {t('Save')}
              </Button>
              <Button onClick={() => setAdding(false)}>{t('Cancel')}</Button>
            </div>
          </div>
        )}
        {rules.map((r) => {
          const cond = [r.transport !== 'any' ? r.transport : '', r.cidr, r.gateway, r.fingerprint]
            .filter(Boolean)
            .join(' · ');
          return (
            <div key={r.id} className="line">
              <Switch
                checked={r.enabled}
                label={r.name}
                onChange={(enabled) =>
                  void update({
                    networkSwitchRules: rules.map((item) =>
                      item.id === r.id ? { ...item, enabled } : item,
                    ),
                  })
                }
              />
              <span className="grow clip">
                <b>{r.name}</b>
                {cond ? ` (${cond})` : ''} → {r.targetName}: {r.choice}
                {r.fallbackChoice ? ` / ${r.fallbackChoice}` : ''}
              </span>
              <Button
                kind="quiet"
                small
                icon={t('Remove')}
                onClick={() =>
                  void update(
                    { networkSwitchRules: rules.filter((item) => item.id !== r.id) },
                    t('Removed'),
                  )
                }
              >
                <Trash2 size={13} />
              </Button>
            </div>
          );
        })}
      </section>
    </>
  );
}

function CoreVersion() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const { status, busy, updateCore, changeCore } = useCore();
  const { release, download, checking, check } = useCoreRelease();
  const coreUpdate = useAtomValue(coreUpdateAtom);
  const [[newest, bundled], setVersions] = useState(['', '']);
  useEffect(() => void tauriApi.coreVersions().then((v) => v && setVersions(v), () => {}), [status, coreUpdate, release]);

  const hint = coreUpdate
    ? t('In use {0}, ready to use {1}', coreUpdate.current, coreUpdate.next)
    : release
      ? t('{0} is available, {1}', release.version, formatBytes(release.size))
      : newest;
  return (
    <>
      <SettingRow label={t('Core version')} hint={hint}>
        {newest !== bundled && (
          <Button
            disabled={busy}
            onClick={() =>
              askConfirm({
                title: t('Use the core of the app again?'),
                body: t('{0} is removed and {1} is used.', newest, bundled),
                action: t('Go back'),
                run: () => changeCore(false),
              })
            }
          >
            {t('Go back')}
          </Button>
        )}
        {coreUpdate ? (
          <Button kind="primary" busy={busy} onClick={() => void updateCore()}>
            {t('Update core')}
          </Button>
        ) : release ? (
          <Button kind="primary" busy={busy} onClick={() => void changeCore(true)}>
            {download === null ? t('Download and update') : t('Downloading {0}%', download)}
          </Button>
        ) : (
          <Button busy={checking} disabled={busy} onClick={() => void check()}>
            {checking ? t('Checking…') : t('Check for updates')}
          </Button>
        )}
      </SettingRow>
      <SettingRow
        label={t('Check for core updates automatically')}
        hint={t('Asks GitHub once a day. Every download is checked against its SHA-256.')}
      >
        <Switch
          checked={settings.checkCoreUpdates}
          label={t('Check for core updates automatically')}
          onChange={(checkCoreUpdates) => void update({ checkCoreUpdates })}
        />
      </SettingRow>
    </>
  );
}

function CoreSettings() {
  const { t } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { settings, update } = useSettings();
  const setSettings = useSetAtom(appSettingsAtom);
  const { running, status } = useCore();
  const platform = useAtomValue(platformInfoAtom);
  const [config, setConfig] = useState<Record<string, unknown> | null>(null);
  const [overrides, setOverrides] = useState<RuntimeOverrideItem[]>([]);
  const [files, setFiles] = useState<ResourceFileInfo[]>([]);

  const load = useCallback(async () => {
    void tauriApi.listGeoResources().then((list) => setFiles(list ?? []), () => {});
    if (!running) return setConfig(null);
    void caliboxApi.getConfigs(api).then(setConfig, () => {});
    void caliboxApi.getConfigOverrides(api).then((res) => setOverrides(res.items ?? []), () => {});
  }, [api, running]);
  useEffect(() => void load(), [load]);
  useRefresh(load);

  const change = async (action: () => Promise<unknown>, done?: string) => {
    await attempt(action, done);
    await load();
  };
  const toggle = (key: string, label: string, hint?: string) => (
    <SettingRow label={label} hint={hint}>
      <Switch checked={Boolean(config?.[key])} label={label} onChange={(v) => void change(() => caliboxApi.patchConfigs(api, { [key]: v }))} />
    </SettingRow>
  );

  return (
    <div className="narrow">
      {running && config && (
        <section className="section">
          <h2>
            <Cpu size={17} aria-hidden="true" />
            {t('Running core')}
          </h2>
          <SettingRow label={t('Log level')}>
            <Select
              label={t('Log level')}
              value={String(config['log-level'] ?? 'info')}
              onChange={(level) => void change(() => caliboxApi.patchConfigs(api, { 'log-level': level }))}
              options={[
                { value: 'debug', label: t('Debug') },
                { value: 'info', label: t('Info') },
                { value: 'warning', label: t('Warning') },
                { value: 'error', label: t('Error') },
                { value: 'silent', label: t('Silent') },
              ]}
            />
          </SettingRow>
          {toggle('sniffing', t('Sniff domains'), t('Reads domain names from traffic so rules can match.'))}
          {toggle('unified-delay', t('Unified delay'), t('Leaves handshake time out of delay tests.'))}
          {toggle('persist-runtime-config', t('Keep these changes after a restart'))}
          <SettingRow label={t('Maintenance')}>
            <Button small onClick={() => void change(() => caliboxApi.flushDns(api), t('DNS cache cleared'))}>
              {t('Clear DNS')}
            </Button>
            <Button small onClick={() => void change(() => caliboxApi.flushFakeIp(api), t('Fake-IP cleared'))}>
              {t('Clear Fake-IP')}
            </Button>
            <Button small onClick={() => void change(() => caliboxApi.notifyNetworkChanged(api), t('Reconnected'))}>
              {t('Reconnect nodes')}
            </Button>
          </SettingRow>
          {overrides.length > 0 && (
            <>
              <div className="subhead" style={{ marginTop: 14 }}>
                {t('Saved changes')}
                <Button
                  small
                  onClick={() =>
                    askConfirm({
                      title: t('Restore all profile values?'),
                      body: t('{0} change(s) will be removed.', overrides.length),
                      action: t('Restore all'),
                      run: () => change(() => caliboxApi.clearConfigOverrides(api)),
                    })
                  }
                >
                  {t('Restore all')}
                </Button>
              </div>
              <table className="table">
                <tbody>
                  {overrides.map((o) => (
                    <tr key={o.key}>
                      <td>{o.key}</td>
                      <td title={JSON.stringify(o.value)}>
                        {JSON.stringify(o.value)}
                        <small>{t('profile: {0}', JSON.stringify(o.base_value) ?? '—')}</small>
                      </td>
                      <td className="right" style={{ width: 44 }}>
                        <Button
                          kind="quiet"
                          small
                          icon={t('Restore this item')}
                          onClick={() => void change(() => caliboxApi.deleteConfigOverride(api, o.key))}
                        >
                          <RotateCcw size={13} />
                        </Button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </>
          )}
        </section>
      )}
      <section className="section">
        <h2>
          <Package size={17} aria-hidden="true" />
          {t('Program')}
        </h2>
        <SettingRow label={t('Core location')} hint={t('Choose a file to override the bundled core.')}>
          {settings.coreBinaryPath && (
            <span className="muted mono clip" style={{ maxWidth: 240 }} title={settings.coreBinaryPath}>
              {settings.coreBinaryPath}
            </span>
          )}
          {settings.coreBinaryPath && (
            <Button onClick={() => void update({ coreBinaryPath: null })}>
              {t('Use bundled')}
            </Button>
          )}
          <Button
            onClick={() =>
              void attempt(async () => {
                const next = await tauriApi.selectCoreBinary();
                if (next) setSettings(next);
              })
            }
          >
            {t('Browse')}
          </Button>
        </SettingRow>
        <CoreVersion />
        <KeyValue label={t('In use')}>{status.binaryPath || platform?.coreBinaryPath || '—'}</KeyValue>
        <KeyValue label={t('Controller')}>
          {status.controller.host}:{status.controller.port}
        </KeyValue>
        <KeyValue label={t('Process ID')}>{status.pid ?? '—'}</KeyValue>
        <KeyValue label={t('System')}>{platform ? `${platform.platform} ${platform.arch}` : '—'}</KeyValue>
      </section>
      <section className="section">
        <div className="subhead">
          {t('IP and domain data')}
          <Button small disabled={!running} onClick={() => void change(() => caliboxApi.upgradeGeo(api), t('Updated'))}>
            {t('Update')}
          </Button>
        </div>
        {files.map((f) => (
          <div key={f.name} className="line">
            <span className="grow clip">{f.name}</span>
            {f.exists ? <span className="muted num">{formatBytes(f.byteSize)}</span> : <Tag>{t('Not downloaded yet, fetched when needed')}</Tag>}
          </div>
        ))}
      </section>
    </div>
  );
}

function Backup() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const setSettings = useSetAtom(appSettingsAtom);
  const [dav, setDav] = useState(settings.webdav);
  const [backupPassword, setBackupPassword] = useState('');
  const [skipInvalid, setSkipInvalid] = useState(true);
  const [snapshots, setSnapshots] = useState<WebDavSnapshotInfo[] | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => setDav(settings.webdav), [settings.webdav]);

  const run = async (action: () => Promise<unknown>) => {
    setBusy(true);
    await attempt(action);
    setBusy(false);
  };
  const cloud = (action: () => Promise<string>, done: string) =>
    run(async () => {
      await update({ webdav: dav });
      await action();
      notify(done, 'success');
    });
  const restored = (res: BackupRestoreResult) => {
    setSettings(res.settings);
    refreshAll();
    if (res.skippedProfiles.length > 0) {
      notify(
        t(
          'Restored {0} profile(s), skipped {1} invalid',
          res.importedCount,
          res.skippedProfiles.length,
        ),
        'info',
      );
    } else {
      notify(t('Backup restored'), 'success');
    }
  };
  const confirmRestore = (action: () => Promise<unknown>) =>
    askConfirm({
      title: t('Restore a backup?'),
      body: t('Profiles and shared preferences are replaced. Settings for this computer are kept: core location, controller, startup and close actions, system proxy and PAC script, TUN, LAN access, rule database URLs, and update settings.'),
      action: t('Restore'),
      run: () => run(action),
    });
  const field = (key: keyof typeof dav, label: string, type?: string, placeholder?: string) => (
    <Field label={label}>
      <input
        className="input"
        type={type}
        placeholder={placeholder}
        value={dav[key]}
        onChange={(e) => setDav({ ...dav, [key]: e.target.value })}
        onBlur={() => dav[key] !== settings.webdav[key] && void update({ webdav: dav })}
      />
    </Field>
  );

  return (
    <div className="narrow">
      <section className="section stack">
        <h2>
          <KeyRound size={17} aria-hidden="true" />
          {t('Encryption & compatibility')}
        </h2>
        <Field label={t('Backup password (optional)')}>
          <input
            className="input"
            type="password"
            placeholder={t('Leave empty for unencrypted v2 backup')}
            value={backupPassword}
            onChange={(e) => setBackupPassword(e.target.value)}
          />
        </Field>
        <p className="muted">
          {t('Encrypts subscription URLs and node keys with ChaCha20-Poly1305. Compatible between Desktop and Android.')}
        </p>
        <SettingRow label={t('Skip invalid profiles on restore')}>
          <Switch
            checked={skipInvalid}
            label={t('Skip invalid profiles on restore')}
            onChange={setSkipInvalid}
          />
        </SettingRow>
      </section>
      <section className="section">
        <h2>
          <HardDrive size={17} aria-hidden="true" />
          {t('Local file')}
        </h2>
        <SettingRow label={t('Settings and all profiles')} hint={t('The file contains subscription links and passwords. Keep it safe.')}>
          <Button
            disabled={busy}
            onClick={() =>
              void run(async () => {
                if (await tauriApi.exportBackup(backupPassword || undefined))
                  notify(t('Backup exported'), 'success');
              })
            }
          >
            {t('Export')}
          </Button>
          <Button
            disabled={busy}
            onClick={() =>
              confirmRestore(async () => {
                const next = await tauriApi.importBackup(backupPassword || undefined, skipInvalid);
                if (next) restored(next);
              })
            }
          >
            {t('Restore')}
          </Button>
        </SettingRow>
        <p className="muted" style={{ marginTop: 10 }}>
          {t('Restore keeps device settings on this computer: core location, controller, startup and close actions, system proxy and PAC script, TUN, LAN access, rule database URLs, and update settings.')}
        </p>
      </section>
      <section className="section stack">
        <h2>
          <Cloud size={17} aria-hidden="true" />
          WebDAV
        </h2>
        {field('url', t('Address'), undefined, 'https://')}
        {isPublicPlaintextHttpUrl(dav.url) && (
          <small style={{ color: 'var(--warning)' }}>
            {t('Use HTTPS for public WebDAV servers. Plain HTTP with a password is only allowed on private network addresses.')}
          </small>
        )}
        <div className="pair">
          {field('username', t('User name'))}
          {field('password', t('Password'), 'password')}
        </div>
        {field('fileName', t('Backup file name'))}
        <div className="row wrap">
          <Button
            kind="primary"
            disabled={busy || !dav.url}
            onClick={() =>
              void cloud(
                () => tauriApi.webdavUploadBackup(dav, backupPassword || undefined),
                t('Backup uploaded'),
              )
            }
          >
            {t('Upload backup')}
          </Button>
          <Button
            disabled={busy || !dav.url}
            onClick={() =>
              confirmRestore(async () =>
                restored(
                  await tauriApi.webdavRestoreBackup(
                    dav,
                    undefined,
                    backupPassword || undefined,
                    skipInvalid,
                  ),
                ),
              )
            }
          >
            {t('Restore from cloud')}
          </Button>
          <Button
            disabled={busy || !dav.url}
            onClick={() =>
              void run(async () => {
                await update({ webdav: dav });
                setSnapshots(await tauriApi.webdavListBackups(dav));
              })
            }
          >
            {t('Snapshots')}
          </Button>
          <Button disabled={busy || !dav.url} onClick={() => void cloud(() => tauriApi.testWebdavConnection(dav), t('Connection works'))}>
            {t('Test connection')}
          </Button>
        </div>
        {snapshots && (
          <div className="stack" style={{ marginTop: 8 }}>
            {snapshots.length === 0 ? (
              <p className="muted">{t('No cloud snapshots found')}</p>
            ) : (
              snapshots.map((s) => (
                <div key={s.fileName} className="line">
                  <span className="grow clip mono">{s.fileName}</span>
                  {s.encrypted && <Tag>{t('Encrypted')}</Tag>}
                  {s.size !== null && <span className="muted num">{formatBytes(s.size)}</span>}
                  <Button
                    small
                    disabled={busy}
                    onClick={() =>
                      confirmRestore(async () =>
                        restored(
                          await tauriApi.webdavRestoreBackup(
                            dav,
                            s.fileName,
                            backupPassword || undefined,
                            skipInvalid,
                          ),
                        ),
                      )
                    }
                  >
                    {t('Restore')}
                  </Button>
                </div>
              ))
            )}
          </div>
        )}
      </section>
    </div>
  );
}

function Appearance() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  return (
    <div className="narrow">
      <section className="section">
      <SettingRow label={t('Theme')}>
        <Segmented
          value={settings.themeMode}
          label={t('Theme')}
          onChange={(themeMode: ThemeMode) => void update({ themeMode })}
          options={[
            { value: 'system', label: t('Follow system') },
            { value: 'light', label: t('Light') },
            { value: 'dark', label: t('Dark') },
          ]}
        />
      </SettingRow>
      <SettingRow label={t('Minimum width of nodes')} hint={t('Wider cards show longer names, narrower ones fit more in a row.')}>
        <Select
          label={t('Minimum width of nodes')}
          value={String(settings.nodeMinWidth)}
          onChange={(width) => void update({ nodeMinWidth: Number(width) })}
          options={[150, 175, 200, 230, 260, 300, 360].map((width) => ({ value: String(width), label: `${width} px` }))}
        />
      </SettingRow>
      <SettingRow label={t('Pure black in dark theme')}>
        <Switch checked={settings.pureBlack} label={t('Pure black in dark theme')} onChange={(pureBlack) => void update({ pureBlack })} />
      </SettingRow>
      <SettingRow label={t('Accent colour')}>
        <span className="row" style={{ gap: 12, marginRight: 8 }}>
          {ACCENT_PRESETS.map((p) => (
            <button
              key={p.id}
              type="button"
              className="swatch"
              style={{ background: p.seed }}
              title={t(p.name)}
              aria-label={t(p.name)}
              aria-pressed={settings.accentPreset === p.id}
              onClick={() => void update({ accentPreset: p.id })}
            />
          ))}
        </span>
        <TextSetting
          width={96}
          label={t('Custom colour')}
          placeholder="#2563EB"
          value={settings.accentPreset === 'custom' ? (settings.customAccentHex ?? '') : ''}
          onSave={(text) => {
            const hex = normalizeHexColor(text);
            if (hex) void update({ accentPreset: 'custom', customAccentHex: hex });
            else notify(t('Enter a colour like #RRGGBB'), 'error');
          }}
        />
      </SettingRow>
      </section>
      <section className="section">
        <h2>
          <LayoutGrid size={17} aria-hidden="true" />
          {t('Nodes page')}
        </h2>
        <NodeDisplay />
      </section>
      <section className="section">
        <h2>
          <Keyboard size={17} aria-hidden="true" />
          {t('Shortcuts')}
        </h2>
        <KeyValue label="Ctrl + 1–9">{t('Switch pages')}</KeyValue>
        <KeyValue label="Ctrl + F  ·  /">{t('Search')}</KeyValue>
        <KeyValue label="Ctrl + R">{t('Refresh')}</KeyValue>
      </section>
    </div>
  );
}

const SECTIONS = { general: General, network: NetworkSettings, core: CoreSettings, backup: Backup, appearance: Appearance };

export function SettingsPage() {
  const { t } = useI18n();
  const [section, setSection] = useAtom(settingsSectionAtom);
  const Section = SECTIONS[section];
  return (
    <Page fill title={t('Settings')}>
      <Tabs
        value={section}
        onChange={setSection}
        options={[
          { value: 'general', label: t('General'), icon: SlidersHorizontal },
          { value: 'network', label: t('Network'), icon: Network },
          { value: 'core', label: t('Core'), icon: Cpu },
          { value: 'backup', label: t('Backup'), icon: Archive },
          { value: 'appearance', label: t('Appearance'), icon: Palette },
        ]}
      />
      <TabPanel index={Object.keys(SECTIONS).indexOf(section)} className="scroll">
        <Section />
      </TabPanel>
    </Page>
  );
}
