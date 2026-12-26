import { useAtom } from 'jotai';
import { useSettings } from '~/app/useSettings';
import { useI18n } from '~/i18n';
import { hideFailedAtom, nodeSortAtom } from '~/store/nodes';
import { Select, SettingRow, Switch } from './ui';

export function NodeDisplay() {
  const { tr } = useI18n();
  const { settings, update } = useSettings();
  const [sort, setSort] = useAtom(nodeSortAtom);
  const [hideFailed, setHideFailed] = useAtom(hideFailedAtom);
  const flags = tr('识别地区并显示国旗', 'Recognize location and show flag');
  const fold = tr('折叠中转节点', 'Fold relay variants');
  const hide = tr('隐藏超时节点', 'Hide failed nodes');
  return (
    <>
      <SettingRow label={flags} hint={tr('从名称识别，例如 香港 01、US-02、land_vl_twmv1。', 'Read from the name, such as US-02 or land_vl_twmv1.')}>
        <Switch checked={settings.showRegionFlags} label={flags} onChange={(showRegionFlags) => void update({ showRegionFlags })} />
      </SettingRow>
      <SettingRow
        label={fold}
        hint={tr('名称末尾带 {标记} 的节点收进同名节点里，点开再选，例如 base{vhk1u}。', 'Nodes named base{tag} are folded into one tile. Click it to choose.')}
      >
        <Switch checked={settings.foldRelayNodes} label={fold} onChange={(foldRelayNodes) => void update({ foldRelayNodes })} />
      </SettingRow>
      <SettingRow label={hide}>
        <Switch checked={hideFailed} label={hide} onChange={setHideFailed} />
      </SettingRow>
      <SettingRow label={tr('节点排序', 'Node order')}>
        <Select
          value={sort}
          label={tr('节点排序', 'Node order')}
          onChange={setSort}
          options={[
            { value: 'default', label: tr('默认顺序', 'Default order') },
            { value: 'delay', label: tr('延迟最低', 'Lowest delay') },
            { value: 'name', label: tr('按名称', 'By name') },
          ]}
        />
      </SettingRow>
    </>
  );
}
