import { describe, expect, it } from 'bun:test';
import { groupRelayVariants, parseDrawerName, parseRelayName } from './relayNames';

describe('parseRelayName', () => {
  it('parses valid base{tag} relay names', () => {
    expect(parseRelayName('HK-01{Relay-A}')).toEqual({ base: 'HK-01', tag: 'Relay-A' });
    expect(parseRelayName('US Node {Home}')).toEqual({ base: 'US Node ', tag: 'Home' });
  });

  it('rejects invalid or empty relay names', () => {
    expect(parseRelayName('HK-01')).toBeNull();
    expect(parseRelayName('{Tag}')).toBeNull();
    expect(parseRelayName('HK-01{}')).toBeNull();
    expect(parseRelayName('HK-01{   }')).toBeNull();
    expect(parseRelayName('HK-01{Tag} extra')).toBeNull();
  });
});

describe('parseDrawerName', () => {
  it('parses drawer names formatted as label [Drawer]', () => {
    expect(parseDrawerName('Netflix [Streaming]')).toEqual({
      drawer: 'Streaming',
      label: 'Netflix',
    });
    expect(parseDrawerName('YouTube[Media]')).toEqual({
      drawer: 'Media',
      label: 'YouTube',
    });
  });

  it('returns null when drawer suffix is missing or empty', () => {
    expect(parseDrawerName('Proxy')).toBeNull();
    expect(parseDrawerName('Proxy []')).toBeNull();
    expect(parseDrawerName('[OnlyDrawer]')).toBeNull();
  });
});

describe('groupRelayVariants', () => {
  it('groups variants under their base even when the base is absent', () => {
    const result = groupRelayVariants([
      'HK-01',
      'HK-01{Relay-A}',
      'HK-01{Relay-B}',
      'Orphan{Relay-A}',
      'JP-01',
    ]);

    expect(Array.from(result.entries())).toEqual([
      ['HK-01', ['HK-01{Relay-A}', 'HK-01{Relay-B}']],
      ['Orphan', ['Orphan{Relay-A}']],
    ]);
  });
});
