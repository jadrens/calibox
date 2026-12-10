import { describe, expect, it } from 'bun:test';
import {
  DEFAULT_PAC_TEMPLATE,
  DEFAULT_WEB_PANEL_URL,
  GEO_PRESETS,
  buildWebPanelUrl,
} from './presets';

describe('GEO_PRESETS and DEFAULT_PAC_TEMPLATE', () => {
  it('configures loyalsoldier preset with Country.mmdb and GeoLite2-ASN.mmdb URLs', () => {
    const loyalsoldier = GEO_PRESETS.find((preset) => preset.id === 'loyalsoldier');
    expect(loyalsoldier).toBeDefined();
    expect(loyalsoldier?.mmdbUrl).toBe(
      'https://github.com/Loyalsoldier/geoip/releases/latest/download/Country.mmdb'
    );
    expect(loyalsoldier?.asnUrl).toBe(
      'https://github.com/MetaCubeX/meta-rules-dat/releases/download/latest/GeoLite2-ASN.mmdb'
    );
    expect(loyalsoldier?.geoipUrl).toContain('Loyalsoldier');
    expect(loyalsoldier?.geositeUrl).toContain('Loyalsoldier');
  });

  it('provides unique preset IDs and bilingual labels', () => {
    const ids = GEO_PRESETS.map((p) => p.id);
    expect(new Set(ids).size).toBe(ids.length);
    for (const preset of GEO_PRESETS) {
      expect(preset.labelEn.trim().length).toBeGreaterThan(0);
      expect(preset.labelZh.trim().length).toBeGreaterThan(0);
    }
  });

  it('includes %mixed-port% placeholder in DEFAULT_PAC_TEMPLATE', () => {
    expect(DEFAULT_PAC_TEMPLATE).toContain('%mixed-port%');
    expect(DEFAULT_PAC_TEMPLATE).toContain('FindProxyForURL');
    expect(DEFAULT_PAC_TEMPLATE).toContain('PROXY 127.0.0.1:%mixed-port%');
  });
});

describe('buildWebPanelUrl', () => {
  it('populates hostname, port, and secret for IPv4 controller', () => {
    const url = buildWebPanelUrl('https://metacubexd.pages.dev/', {
      host: '127.0.0.1',
      port: 9090,
      secret: 's3cr3t',
      source: 'managed',
    });
    const parsed = new URL(url);
    expect(parsed.searchParams.get('hostname')).toBe('127.0.0.1');
    expect(parsed.searchParams.get('port')).toBe('9090');
    expect(parsed.searchParams.get('secret')).toBe('s3cr3t');
  });

  it('handles IPv6 host and omits secret when empty', () => {
    const url = buildWebPanelUrl('https://board.example.com/', {
      host: '::1',
      port: 9097,
      secret: '',
      source: 'manual',
    });
    const parsed = new URL(url);
    expect(parsed.searchParams.get('hostname')).toBe('::1');
    expect(parsed.searchParams.get('port')).toBe('9097');
    expect(parsed.searchParams.has('secret')).toBe(false);
  });

  it('falls back to DEFAULT_WEB_PANEL_URL when baseUrl is blank and returns raw on invalid URL', () => {
    const fromBlank = buildWebPanelUrl('   ', {
      host: '',
      port: 0,
      secret: '',
      source: 'managed',
    });
    const parsed = new URL(fromBlank);
    expect(fromBlank.startsWith(DEFAULT_WEB_PANEL_URL)).toBe(true);
    expect(parsed.searchParams.get('hostname')).toBe('127.0.0.1');
    expect(parsed.searchParams.get('port')).toBe('9090');

    expect(
      buildWebPanelUrl('not a valid url', {
        host: '127.0.0.1',
        port: 9090,
        secret: '',
        source: 'managed',
      })
    ).toBe('not a valid url');
  });
});
