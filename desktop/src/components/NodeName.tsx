import { useAtomValue } from 'jotai';
import { memo } from 'react';
import { showRegionFlagsAtom } from '~/store/app';
import { regionOf, startsWithEmoji, withoutFlag } from '~/utils/regions';
import { brandIcon, DefaultGroupIcon } from './brandIcons';

const FLAGS = import.meta.glob<string>(
  '/node_modules/country-flag-icons/3x2/{HK,TW,MO,CN,JP,KR,SG,US,CA,GB,EU,DE,FR,NL,RU,TR,AU,NZ,ID,IN,MY,TH,VN,PH,IT,ES,PT,CH,AT,SE,NO,FI,PL,UA,IE,AE,IL,KZ,ZA,MX,BR,AR}.svg',
  { query: '?url', import: 'default', eager: true },
);

export const NodeName = memo(function NodeName({ name, group, size = 15 }: { name: string; group?: boolean; size?: number }) {
  const showRegionFlags = useAtomValue(showRegionFlagsAtom);
  const Brand = group ? brandIcon(name) : null;
  const region = showRegionFlags && !Brand ? regionOf(name) : null;
  const emoji = startsWithEmoji(name);
  let icon = null;
  if (region) icon = <img src={FLAGS[`/node_modules/country-flag-icons/3x2/${region.toUpperCase()}.svg`]} alt="" width={size + 3} />;
  else if (Brand) icon = <Brand size={size} />;
  else if (group && !emoji) icon = <DefaultGroupIcon size={size} />;
  return (
    <>
      {icon && (
        <span className="name-icon" aria-hidden="true">
          {icon}
        </span>
      )}
      {region ? withoutFlag(name) : name}
    </>
  );
});
