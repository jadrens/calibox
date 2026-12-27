import { useAtom } from 'jotai';
import { useSettings } from '~/app/useSettings';
import { useI18n } from '~/i18n';
import { hideFailedAtom, nodeSortAtom } from '~/store/nodes';
import { Select, SettingRow, Switch } from './ui';

export function NodeDisplay() {
  const { t } = useI18n();
  const { settings, update } = useSettings();
  const [sort, setSort] = useAtom(nodeSortAtom);
  const [hideFailed, setHideFailed] = useAtom(hideFailedAtom);
  const flags = t('Recognize location and show flag');
  const fold = t('Fold relay variants');
  const hide = t('Hide failed nodes');
  return (
    <>
      <SettingRow label={flags} hint={t('Read from the name, such as US-02 or land_vl_twmv1.')}>
        <Switch checked={settings.showRegionFlags} label={flags} onChange={(showRegionFlags) => void update({ showRegionFlags })} />
      </SettingRow>
      <SettingRow
        label={fold}
        hint={t('Nodes named base{tag} are folded into one tile. Click it to choose.')}
      >
        <Switch checked={settings.foldRelayNodes} label={fold} onChange={(foldRelayNodes) => void update({ foldRelayNodes })} />
      </SettingRow>
      <SettingRow label={hide}>
        <Switch checked={hideFailed} label={hide} onChange={setHideFailed} />
      </SettingRow>
      <SettingRow label={t('Node order')}>
        <Select
          value={sort}
          label={t('Node order')}
          onChange={setSort}
          options={[
            { value: 'default', label: t('Default order') },
            { value: 'delay', label: t('Lowest delay') },
            { value: 'name', label: t('By name') },
          ]}
        />
      </SettingRow>
    </>
  );
}
