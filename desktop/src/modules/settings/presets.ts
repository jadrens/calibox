import type { ControllerConfig, GeoDataPreset } from '../../types/ipc';

export interface GeoPresetOption {
  id: GeoDataPreset;
  labelEn: string;
  labelZh: string;
  descriptionEn: string;
  descriptionZh: string;
  geoipUrl?: string;
  geositeUrl?: string;
  mmdbUrl?: string;
  asnUrl?: string;
}

export const GEO_PRESETS: GeoPresetOption[] = [
  {
    id: 'profile',
    labelEn: 'Use Profile Settings',
    labelZh: '使用配置文件默认',
    descriptionEn: 'Keep geox-url defined inside the active profile',
    descriptionZh: '保留当前配置文件中的 geox-url 设置',
  },
  {
    id: 'metacubex-github',
    labelEn: 'MetaCubeX (GitHub)',
    labelZh: 'MetaCubeX (GitHub)',
    descriptionEn: 'Official MetaCubeX meta-rules-dat releases on GitHub',
    descriptionZh: 'MetaCubeX 官方 GitHub meta-rules-dat 源',
    geoipUrl: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geoip.dat',
    geositeUrl: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/geosite.dat',
    mmdbUrl: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/country.mmdb',
    asnUrl: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb',
  },
  {
    id: 'metacubex-jsdelivr',
    labelEn: 'MetaCubeX (jsDelivr)',
    labelZh: 'MetaCubeX (jsDelivr)',
    descriptionEn: 'CDN-accelerated MetaCubeX rules via jsDelivr',
    descriptionZh: '通过 jsDelivr CDN 加速的 MetaCubeX 规则源',
    geoipUrl: 'https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geoip.dat',
    geositeUrl: 'https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/geosite.dat',
    mmdbUrl: 'https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/country.mmdb',
    asnUrl: 'https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@release/GeoLite2-ASN.mmdb',
  },
  {
    id: 'loyalsoldier',
    labelEn: 'Loyalsoldier',
    labelZh: 'Loyalsoldier',
    descriptionEn: 'Loyalsoldier v2ray-rules-dat GEO database',
    descriptionZh: 'Loyalsoldier v2ray-rules-dat 规则库',
    geoipUrl: 'https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat',
    geositeUrl: 'https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat',
    mmdbUrl: 'https://github.com/Loyalsoldier/geoip/releases/latest/download/Country.mmdb',
    asnUrl: 'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb',
  },
  {
    id: 'custom',
    labelEn: 'Custom URLs',
    labelZh: '自定义 URL',
    descriptionEn: 'Specify custom download URLs for each GEO database',
    descriptionZh: '手动指定各项 GEO 数据库的下载地址',
  },
];

export const WEB_PANEL_URL_KEY = 'calibox:web-panel-url';
export const DEFAULT_WEB_PANEL_URL = 'https://metacubexd.pages.dev/';

export const DEFAULT_PAC_TEMPLATE = `function FindProxyForURL(url, host) {
  if (
    isPlainHostName(host) ||
    shExpMatch(host, "*.local") ||
    isInNet(dnsResolve(host), "10.0.0.0", "255.0.0.0") ||
    isInNet(dnsResolve(host), "172.16.0.0", "255.240.0.0") ||
    isInNet(dnsResolve(host), "192.168.0.0", "255.255.0.0") ||
    isInNet(dnsResolve(host), "127.0.0.0", "255.0.0.0")
  ) {
    return "DIRECT";
  }
  return "PROXY 127.0.0.1:%mixed-port%; SOCKS5 127.0.0.1:%mixed-port%; DIRECT";
}`;

export function buildWebPanelUrl(baseUrl: string, controller: ControllerConfig): string {
  const cleanBase = baseUrl.trim() || DEFAULT_WEB_PANEL_URL;
  try {
    const url = new URL(cleanBase);
    url.searchParams.set('hostname', controller.host || '127.0.0.1');
    url.searchParams.set('port', String(controller.port || 9090));
    if (controller.secret) {
      url.searchParams.set('secret', controller.secret);
    }
    return url.toString();
  } catch {
    return cleanBase;
  }
}
