import { open, save } from '@tauri-apps/plugin-dialog';
import { useAtomValue, useSetAtom } from 'jotai';
import { RotateCcw } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { caliboxApi } from '~/api/calibox';
import { tauriApi } from '~/api/tauri';
import { useCore, useRefresh } from '~/app/useCore';
import { useSettings } from '~/app/useSettings';
import { NodeDisplay } from '~/components/NodeDisplay';
import { Button, Field, KeyValue, Page, Segmented, Select, SettingRow, Switch, Tabs, Tag } from '~/components/ui';
import { useI18n } from '~/i18n';
import { apiConfigAtom, appSettingsAtom, askConfirm, attempt, coreUpdateAtom, notify, platformInfoAtom, refreshAll, tunStatusAtom } from '~/store/app';
import { ACCENT_PRESETS, normalizeHexColor } from '~/styles/palette';
import type { RuntimeOverrideItem } from '~/types/calibox';
import type { AppSettings, CloseAction, ResourceFileInfo, ThemeMode } from '~/types/ipc';
import { formatBytes } from '~/utils/format';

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
  const { tr } = useI18n();
  const { settings, update } = useSettings();
  const [autostart, setAutostart] = useState(false);
  useEffect(() => void tauriApi.isAutostartEnabled().then(setAutostart, () => {}), []);
  const closing: Record<CloseAction, [string, string]> = {
    light: [tr('轻量模式', 'Light mode'), tr('界面关掉并释放内存，托盘和内核继续工作。', 'The window is unloaded to free memory. Tray and core keep working.')],
    detach: [
      tr('脱机模式', 'Detached mode'),
      tr('程序完全退出，内核继续运行，再打开时自动接上。订阅不会自动更新。', 'The app quits and the core keeps running. Opening the app again reconnects. Subscriptions are not updated meanwhile.'),
    ],
    hide: [tr('隐藏到托盘', 'Hide to tray'), tr('再打开最快，但界面仍占内存。', 'Opens fastest, but the window stays in memory.')],
    quit: [tr('退出并停止内核', 'Quit and stop the core'), tr('代理也会停止。', 'The proxy stops too.')],
  };
  const folders = [
    ['profiles', tr('配置', 'Profiles')],
    ['config', tr('设置', 'Settings')],
    ['work', tr('数据', 'Data')],
    ['logs', tr('日志', 'Logs')],
  ] as const;

  return (
    <div className="narrow">
      <section className="section">
      <SettingRow label={tr('关闭窗口时', 'When the window is closed')} hint={closing[settings.closeAction]?.[1]}>
        <Select
          label={tr('关闭窗口时', 'When the window is closed')}
          value={settings.closeAction}
          onChange={(closeAction) => void update({ closeAction })}
          options={Object.entries(closing).map(([key, [name]]) => ({ value: key as CloseAction, label: name }))}
        />
      </SettingRow>
      <SettingRow label={tr('开机自动打开', 'Open at login')}>
        <Switch
          checked={autostart}
          label={tr('开机自动打开', 'Open at login')}
          onChange={(v) => void attempt(async () => setAutostart(await tauriApi.setAutostartEnabled(v)))}
        />
      </SettingRow>
      <SettingRow label={tr('打开程序时启动内核', 'Start the core when the app opens')}>
        <Switch
          checked={settings.startCoreOnLaunch}
          label={tr('打开程序时启动内核', 'Start the core when the app opens')}
          onChange={(v) => void update({ startCoreOnLaunch: v })}
        />
      </SettingRow>
      <SettingRow label={tr('自动更新订阅', 'Update subscriptions automatically')}>
        <Switch
          checked={settings.autoUpdateProfiles}
          label={tr('自动更新订阅', 'Update subscriptions automatically')}
          onChange={(v) => void update({ autoUpdateProfiles: v })}
        />
      </SettingRow>
      <SettingRow label={tr('转换其他格式的配置', 'Convert other profile formats')} hint="Clash, Xray, sing-box">
        <Switch
          checked={settings.autoConvertClashProfiles}
          label={tr('转换其他格式的配置', 'Convert other profile formats')}
          onChange={(v) => void update({ autoConvertClashProfiles: v })}
        />
      </SettingRow>
      <SettingRow label={tr('语言', 'Language')}>
        <Segmented
          value={settings.language.startsWith('zh') ? 'zh-CN' : 'en-US'}
          label={tr('语言', 'Language')}
          onChange={(language) => void update({ language })}
          options={[
            { value: 'zh-CN', label: '中文' },
            { value: 'en-US', label: 'English' },
          ]}
        />
      </SettingRow>
      <SettingRow label={tr('打开文件夹', 'Open a folder')}>
        {folders.map(([id, name]) => (
          <Button key={id} small onClick={() => void attempt(() => tauriApi.openAppDir(id))}>
            {name}
          </Button>
        ))}
      </SettingRow>
      </section>
    </div>
  );
}

function NetworkSettings() {
  const { tr } = useI18n();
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
        <h2>{tr('系统代理', 'System proxy')}</h2>
        <SettingRow label={tr('方式', 'Method')} hint={tr('脱机模式只能用「地址和端口」，会自动切换。', 'Detached mode only supports address and port and switches by itself.')}>
          <Segmented
            value={settings.systemProxyMode === 'pac' ? 'pac' : 'manual'}
            label={tr('方式', 'Method')}
            onChange={(systemProxyMode) => void update({ systemProxyMode })}
            options={[
              { value: 'manual', label: tr('地址和端口', 'Address and port') },
              { value: 'pac', label: tr('PAC 脚本', 'PAC script') },
            ]}
          />
        </SettingRow>
        <SettingRow label={tr('不走代理的地址', 'Addresses that skip the proxy')}>
          <TextSetting
            width={360}
            label={tr('不走代理的地址', 'Addresses that skip the proxy')}
            value={settings.systemProxyBypass}
            onSave={(systemProxyBypass) => void update({ systemProxyBypass })}
          />
        </SettingRow>
        {settings.systemProxyMode === 'pac' && (
          <div style={{ paddingTop: 12 }}>
            <Field label={tr('PAC 脚本，留空使用默认脚本', 'PAC script; leave empty for the default')}>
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
        <h2>TUN</h2>
        <SettingRow
          label={tr('权限', 'Permission')}
          hint={
            windows && tun.capabilities.includes('service-outdated')
              ? tr('内核更新过，需要重新授权。', 'The core was updated and needs approval again.')
              : tun.privilegeReady
                ? tr('已授权，可以使用 TUN。', 'Authorized. TUN is ready to use.')
                : tr('授权一次后就能使用 TUN。', 'Approve once to use TUN.')
          }
        >
          {windows && tun.serviceInstalled && (
            <Button
              kind="danger"
              disabled={busy}
              onClick={() =>
                askConfirm({
                  title: tr('移除后台服务？', 'Remove the background service?'),
                  body: tr('移除后要用 TUN 需重新授权。', 'TUN will need approval again.'),
                  action: tr('移除', 'Remove'),
                  run: () => attempt(async () => setTun(await tauriApi.removeTunService()), tr('已移除', 'Removed')),
                })
              }
            >
              {tr('移除服务', 'Remove service')}
            </Button>
          )}
          {canAuthorize && (
            <Button kind={tun.privilegeReady ? undefined : 'primary'} disabled={busy} onClick={() => void authorize()}>
              {tun.privilegeReady ? tr('重新授权', 'Authorize again') : tr('授权', 'Authorize')}
            </Button>
          )}
        </SettingRow>
        <SettingRow label={tr('协议栈', 'Network stack')}>
          <Select
            label={tr('协议栈', 'Network stack')}
            value={windows ? 'smoltcp' : (over.tunStack ?? 'mixed')}
            disabled={windows}
            onChange={(tunStack) => setOver({ tunStack })}
            options={['mixed', 'system', 'smoltcp'].map((value) => ({ value, label: value }))}
          />
        </SettingRow>
        <SettingRow label={tr('网卡名称', 'Adapter name')}>
          <TextSetting
            width={150}
            label={tr('网卡名称', 'Adapter name')}
            placeholder={tr('按配置', 'From profile')}
            value={over.tunDevice ?? ''}
            onSave={(v) => setOver({ tunDevice: v || null })}
          />
        </SettingRow>
        <SettingRow label="MTU">
          <TextSetting
            width={150}
            type="number"
            label="MTU"
            placeholder={tr('按配置', 'From profile')}
            value={over.tunMtu ? String(over.tunMtu) : ''}
            onSave={(v) => setOver({ tunMtu: Number.parseInt(v, 10) || null })}
          />
        </SettingRow>
      </section>
      <section className="section">
        <h2>{tr('附加规则', 'Extra rules')}</h2>
        <p className="muted" style={{ margin: '4px 0 10px' }}>
          {tr('每行一条，对所有配置生效。', 'One per line. They apply to every profile.')}
        </p>
        <div className="pair">
          <Field label={tr('加在最前面', 'Before all rules')}>
            <textarea className="input" value={before} onChange={(e) => setBefore(e.target.value)} />
          </Field>
          <Field label={tr('加在最后面', 'After all rules')}>
            <textarea className="input" value={after} onChange={(e) => setAfter(e.target.value)} />
          </Field>
        </div>
        <Button
          style={{ marginTop: 10 }}
          disabled={before === over.prependRules.join('\n') && after === over.appendRules.join('\n')}
          onClick={() =>
            void update({ configOverrides: { ...over, prependRules: lines(before), appendRules: lines(after) } }, tr('已保存', 'Saved'))
          }
        >
          {tr('保存规则', 'Save rules')}
        </Button>
      </section>
    </div>
  );
}

function CoreSettings() {
  const { tr } = useI18n();
  const api = useAtomValue(apiConfigAtom);
  const { settings, update } = useSettings();
  const { running, status, busy, updateCore } = useCore();
  const coreUpdate = useAtomValue(coreUpdateAtom);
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
          <h2>{tr('正在运行的内核', 'Running core')}</h2>
          <SettingRow label={tr('日志级别', 'Log level')}>
            <Select
              label={tr('日志级别', 'Log level')}
              value={String(config['log-level'] ?? 'info')}
              onChange={(level) => void change(() => caliboxApi.patchConfigs(api, { 'log-level': level }))}
              options={[
                { value: 'debug', label: tr('调试', 'Debug') },
                { value: 'info', label: tr('信息', 'Info') },
                { value: 'warning', label: tr('警告', 'Warning') },
                { value: 'error', label: tr('错误', 'Error') },
                { value: 'silent', label: tr('不记录', 'Silent') },
              ]}
            />
          </SettingRow>
          {toggle('sniffing', tr('嗅探域名', 'Sniff domains'), tr('从流量里识别域名，用来匹配规则。', 'Reads domain names from traffic so rules can match.'))}
          {toggle('unified-delay', tr('统一延迟', 'Unified delay'), tr('测速时不算握手时间。', 'Leaves handshake time out of delay tests.'))}
          {toggle('persist-runtime-config', tr('重启后保留这些修改', 'Keep these changes after a restart'))}
          <SettingRow label={tr('维护', 'Maintenance')}>
            <Button small onClick={() => void change(() => caliboxApi.flushDns(api), tr('DNS 缓存已清空', 'DNS cache cleared'))}>
              {tr('清 DNS 缓存', 'Clear DNS')}
            </Button>
            <Button small onClick={() => void change(() => caliboxApi.flushFakeIp(api), tr('Fake-IP 已清空', 'Fake-IP cleared'))}>
              {tr('清 Fake-IP', 'Clear Fake-IP')}
            </Button>
            <Button small onClick={() => void change(() => caliboxApi.notifyNetworkChanged(api), tr('已重新连接', 'Reconnected'))}>
              {tr('重连节点', 'Reconnect nodes')}
            </Button>
          </SettingRow>
          {overrides.length > 0 && (
            <>
              <div className="subhead" style={{ marginTop: 14 }}>
                {tr('保存过的修改', 'Saved changes')}
                <Button
                  small
                  onClick={() =>
                    askConfirm({
                      title: tr('全部恢复成配置里的值？', 'Restore all profile values?'),
                      body: tr(`会删除 ${overrides.length} 项修改。`, `${overrides.length} change(s) will be removed.`),
                      action: tr('全部恢复', 'Restore all'),
                      run: () => change(() => caliboxApi.clearConfigOverrides(api)),
                    })
                  }
                >
                  {tr('全部恢复', 'Restore all')}
                </Button>
              </div>
              <table className="table">
                <tbody>
                  {overrides.map((o) => (
                    <tr key={o.key}>
                      <td>{o.key}</td>
                      <td title={JSON.stringify(o.value)}>
                        {JSON.stringify(o.value)}
                        <small>{tr(`配置里是 ${JSON.stringify(o.base_value) ?? '—'}`, `profile: ${JSON.stringify(o.base_value) ?? '—'}`)}</small>
                      </td>
                      <td className="right" style={{ width: 44 }}>
                        <Button
                          kind="quiet"
                          small
                          icon={tr('恢复这一项', 'Restore')}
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
        <h2>{tr('程序', 'Program')}</h2>
        <SettingRow label={tr('内核位置', 'Core location')} hint={tr('留空使用自带的内核。', 'Leave empty to use the bundled core.')}>
          <TextSetting
            width={250}
            label={tr('内核位置', 'Core location')}
            value={settings.coreBinaryPath ?? ''}
            onSave={(v) => void update({ coreBinaryPath: v || null })}
          />
          <Button
            onClick={() =>
              void attempt(async () => {
                const path = await open({ multiple: false });
                if (typeof path === 'string') await update({ coreBinaryPath: path });
              })
            }
          >
            {tr('选择', 'Browse')}
          </Button>
        </SettingRow>
        {coreUpdate && (
          <SettingRow
            label={tr('内核有更新', 'Core update available')}
            hint={tr(`正在使用 ${coreUpdate.current}，应用自带 ${coreUpdate.bundled}`, `In use ${coreUpdate.current}, included in the app ${coreUpdate.bundled}`)}
          >
            <Button kind="primary" disabled={busy} onClick={() => void updateCore()}>
              {tr('更新内核', 'Update core')}
            </Button>
          </SettingRow>
        )}
        <KeyValue label={tr('正在使用', 'In use')}>{status.binaryPath || platform?.coreBinaryPath || '—'}</KeyValue>
        <KeyValue label={tr('控制地址', 'Controller')}>
          {status.controller.host}:{status.controller.port}
        </KeyValue>
        <KeyValue label={tr('进程号', 'Process ID')}>{status.pid ?? '—'}</KeyValue>
        <KeyValue label={tr('系统', 'System')}>{platform ? `${platform.platform} ${platform.arch}` : '—'}</KeyValue>
      </section>
      <section className="section">
        <div className="subhead">
          {tr('IP 和域名数据', 'IP and domain data')}
          <Button small disabled={!running} onClick={() => void change(() => caliboxApi.upgradeGeo(api), tr('已更新', 'Updated'))}>
            {tr('更新', 'Update')}
          </Button>
        </div>
        {files.map((f) => (
          <div key={f.name} className="line">
            <span className="grow clip">{f.name}</span>
            {f.exists ? <span className="muted num">{formatBytes(f.byteSize)}</span> : <Tag>{tr('还没下载，用到时自动下载', 'Not downloaded yet, fetched when needed')}</Tag>}
          </div>
        ))}
      </section>
    </div>
  );
}

function Backup() {
  const { tr } = useI18n();
  const { settings, update } = useSettings();
  const setSettings = useSetAtom(appSettingsAtom);
  const [dav, setDav] = useState(settings.webdav);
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
  const restored = (next: AppSettings) => {
    setSettings(next);
    refreshAll();
    notify(tr('备份已恢复', 'Backup restored'), 'success');
  };
  const confirmRestore = (action: () => Promise<unknown>) =>
    askConfirm({
      title: tr('恢复备份？', 'Restore a backup?'),
      body: tr('现在的设置和配置会被备份里的内容覆盖。', 'Current settings and profiles are replaced by the backup.'),
      action: tr('恢复', 'Restore'),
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
      <section className="section">
        <h2>{tr('本地文件', 'Local file')}</h2>
        <SettingRow label={tr('设置和全部配置', 'Settings and all profiles')} hint={tr('文件里有订阅链接和密码，注意保管。', 'The file contains subscription links and passwords. Keep it safe.')}>
          <Button
            disabled={busy}
            onClick={() =>
              void run(async () => {
                const dest = await save({ defaultPath: 'calibox-backup.json' });
                if (!dest) return;
                await tauriApi.exportBackup(dest);
                notify(tr('备份已导出', 'Backup exported'), 'success');
              })
            }
          >
            {tr('导出', 'Export')}
          </Button>
          <Button
            disabled={busy}
            onClick={() =>
              confirmRestore(async () => {
                const src = await open({ multiple: false });
                if (typeof src === 'string') restored(await tauriApi.importBackup(src));
              })
            }
          >
            {tr('恢复', 'Restore')}
          </Button>
        </SettingRow>
      </section>
      <section className="section stack">
        <h2>WebDAV</h2>
        {field('url', tr('地址', 'Address'), undefined, 'https://')}
        <div className="pair">
          {field('username', tr('用户名', 'User name'))}
          {field('password', tr('密码', 'Password'), 'password')}
        </div>
        {field('fileName', tr('备份文件名', 'Backup file name'))}
        <div className="row wrap">
          <Button
            kind="primary"
            disabled={busy || !dav.url}
            onClick={() => void cloud(() => tauriApi.webdavUploadBackup(dav), tr('备份已上传', 'Backup uploaded'))}
          >
            {tr('上传备份', 'Upload backup')}
          </Button>
          <Button disabled={busy || !dav.url} onClick={() => confirmRestore(async () => restored(await tauriApi.webdavRestoreBackup(dav)))}>
            {tr('从云端恢复', 'Restore from cloud')}
          </Button>
          <Button disabled={busy || !dav.url} onClick={() => void cloud(() => tauriApi.testWebdavConnection(dav), tr('连接正常', 'Connection works'))}>
            {tr('测试连接', 'Test connection')}
          </Button>
        </div>
      </section>
    </div>
  );
}

function Appearance() {
  const { tr } = useI18n();
  const { settings, update } = useSettings();
  return (
    <div className="narrow">
      <section className="section">
      <SettingRow label={tr('主题', 'Theme')}>
        <Segmented
          value={settings.themeMode}
          label={tr('主题', 'Theme')}
          onChange={(themeMode: ThemeMode) => void update({ themeMode })}
          options={[
            { value: 'system', label: tr('跟随系统', 'System') },
            { value: 'light', label: tr('浅色', 'Light') },
            { value: 'dark', label: tr('深色', 'Dark') },
          ]}
        />
      </SettingRow>
      <SettingRow label={tr('深色时用纯黑背景', 'Pure black in dark theme')}>
        <Switch checked={settings.pureBlack} label={tr('深色时用纯黑背景', 'Pure black in dark theme')} onChange={(pureBlack) => void update({ pureBlack })} />
      </SettingRow>
      <SettingRow label={tr('强调色', 'Accent colour')}>
        <span className="row" style={{ gap: 12, marginRight: 8 }}>
          {ACCENT_PRESETS.map((p) => (
            <button
              key={p.id}
              type="button"
              className="swatch"
              style={{ background: p.seed }}
              title={tr(p.nameZh, p.nameEn)}
              aria-label={tr(p.nameZh, p.nameEn)}
              aria-pressed={settings.accentPreset === p.id}
              onClick={() => void update({ accentPreset: p.id })}
            />
          ))}
        </span>
        <TextSetting
          width={96}
          label={tr('自定义颜色', 'Custom colour')}
          placeholder="#2563EB"
          value={settings.accentPreset === 'custom' ? (settings.customAccentHex ?? '') : ''}
          onSave={(text) => {
            const hex = normalizeHexColor(text);
            if (hex) void update({ accentPreset: 'custom', customAccentHex: hex });
            else notify(tr('请填写 #RRGGBB 格式的颜色', 'Enter a colour like #RRGGBB'), 'error');
          }}
        />
      </SettingRow>
      </section>
      <section className="section">
        <h2>{tr('节点页', 'Nodes page')}</h2>
        <NodeDisplay />
      </section>
      <section className="section">
        <h2>{tr('快捷键', 'Shortcuts')}</h2>
        <KeyValue label="Ctrl + 1–9">{tr('切换页面', 'Switch pages')}</KeyValue>
        <KeyValue label="Ctrl + F  ·  /">{tr('搜索', 'Search')}</KeyValue>
        <KeyValue label="Ctrl + R">{tr('刷新', 'Refresh')}</KeyValue>
      </section>
    </div>
  );
}

const SECTIONS = { general: General, network: NetworkSettings, core: CoreSettings, backup: Backup, appearance: Appearance };

export function SettingsPage() {
  const { tr } = useI18n();
  const [section, setSection] = useState<keyof typeof SECTIONS>('general');
  const Section = SECTIONS[section];
  return (
    <Page fill title={tr('设置', 'Settings')}>
      <Tabs
        value={section}
        onChange={setSection}
        options={[
          { value: 'general', label: tr('常规', 'General') },
          { value: 'network', label: tr('网络', 'Network') },
          { value: 'core', label: tr('内核', 'Core') },
          { value: 'backup', label: tr('备份', 'Backup') },
          { value: 'appearance', label: tr('外观', 'Appearance') },
        ]}
      />
      <div key={section} className="scroll page-in">
        <Section />
      </div>
    </Page>
  );
}
