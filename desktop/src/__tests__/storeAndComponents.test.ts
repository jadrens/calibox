import { describe, expect, it } from 'bun:test';
import { createStore, getDefaultStore, Provider } from 'jotai';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { brandIcon, DefaultGroupIcon } from '~/components/brandIcons';
import { CalendarView, DayBars, HoursView, LineView } from '~/components/HistoryCharts';
import { NodeName } from '~/components/NodeName';
import { TrafficChart } from '~/components/TrafficChart';
import { TypeLabel } from '~/components/TypeLabel';
import { Button, Empty, GeodataProgressView, Segmented, Switch, Tag, ToastHost } from '~/components/ui';
import { NotRunning } from '~/pages/Home';
import {
  activeTabAtom,
  apiConfigAtom,
  appSettingsAtom,
  askConfirm,
  attempt,
  confirmAtom,
  controllerConfigAtom,
  coreStatusAtom,
  DEFAULT_CORE_STATUS,
  DEFAULT_SETTINGS,
  dismissToast,
  geodataDownloadAtom,
  notify,
  profilesAtom,
  refreshAll,
  toastsAtom,
  trafficHistoryAtom,
} from '~/store/app';
import type { HistoryPoint } from '~/types/calibox';

async function withMockWindow<T>(
  run: (state: { timers: Array<{ fn: () => void; ms: number }>; events: string[] }) => Promise<T> | T,
): Promise<T> {
  const prevWindow = (globalThis as unknown as { window?: unknown }).window;
  const prevCustomEvent = globalThis.CustomEvent;
  const timers: Array<{ fn: () => void; ms: number }> = [];
  const events: string[] = [];

  if (typeof globalThis.CustomEvent === 'undefined') {
    (globalThis as unknown as { CustomEvent: unknown }).CustomEvent = class {
      type: string;
      constructor(type: string) {
        this.type = type;
      }
    };
  }

  (globalThis as unknown as { window: unknown }).window = {
    setTimeout: (fn: () => void, ms: number) => {
      timers.push({ fn, ms });
      return timers.length;
    },
    clearTimeout: () => {},
    dispatchEvent: (ev: { type: string }) => {
      events.push(ev.type);
      return true;
    },
  };

  try {
    return await run({ timers, events });
  } finally {
    if (prevWindow === undefined) {
      delete (globalThis as unknown as { window?: unknown }).window;
    } else {
      (globalThis as unknown as { window: unknown }).window = prevWindow;
    }
    if (prevCustomEvent === undefined) {
      delete (globalThis as unknown as { CustomEvent?: unknown }).CustomEvent;
    } else {
      globalThis.CustomEvent = prevCustomEvent;
    }
  }
}

describe('Jotai state store & UI component rendering', () => {
  it('derives and memoizes apiConfigAtom for IPv4, IPv6, and TLS controllers', () => {
    const store = createStore();
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: {
        host: '::1',
        port: 9443,
        secret: 'k1',
        useTls: true,
        source: 'manual',
      },
    });
    const first = store.get(apiConfigAtom);
    expect(first).toEqual({ baseURL: 'https://[::1]:9443', secret: 'k1' });

    // Unrelated coreStatus mutation preserves referential stability of controllerConfigAtom & apiConfigAtom
    const ctrlRef = store.get(controllerConfigAtom);
    store.set(coreStatusAtom, {
      ...store.get(coreStatusAtom),
      uptimeSecs: 120,
    });
    expect(store.get(controllerConfigAtom)).toBe(ctrlRef);
    expect(store.get(apiConfigAtom)).toBe(first);

    // Pre-bracketed IPv6 is not double-bracketed
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: {
        host: '[::1]',
        port: 9090,
        secret: '',
        useTls: false,
        source: 'profile',
      },
    });
    expect(store.get(apiConfigAtom)).toEqual({ baseURL: 'http://[::1]:9090', secret: '' });
  });

  it('caps toast queue at 5 items, auto-dismisses, and routes attempt/askConfirm/refreshAll', async () => {
    const defaultStore = getDefaultStore();
    defaultStore.set(toastsAtom, []);
    defaultStore.set(confirmAtom, null);

    await withMockWindow(async ({ timers, events }) => {
      for (let i = 1; i <= 7; i++) {
        notify(`msg-${i}`, 'info');
      }
      const toasts = defaultStore.get(toastsAtom);
      expect(toasts.length).toBe(5);
      expect(toasts.map((t) => t.message)).toEqual(['msg-3', 'msg-4', 'msg-5', 'msg-6', 'msg-7']);
      expect(timers[0].ms).toBe(3200);

      dismissToast(toasts[0].id);
      expect(defaultStore.get(toastsAtom).length).toBe(4);

      const okRes = await attempt(async () => 42, 'Saved');
      expect(okRes).toBe(42);
      expect(defaultStore.get(toastsAtom).at(-1)?.tone).toBe('success');

      const errRes = await attempt(async () => {
        throw new Error('boom-failure');
      });
      expect(errRes).toBeUndefined();
      const lastToast = defaultStore.get(toastsAtom).at(-1);
      expect(lastToast?.tone).toBe('error');
      expect(lastToast?.message).toBe('boom-failure');
      expect(timers.at(-1)?.ms).toBe(9000);

      // Firing scheduled auto-dismiss clears the toast
      timers.at(-1)?.fn();
      expect(defaultStore.get(toastsAtom).some((t) => t.id === lastToast?.id)).toBe(false);

      askConfirm({ title: 'Delete?', body: 'Cannot undo', action: 'Delete', run: () => {} });
      expect(defaultStore.get(confirmAtom)?.title).toBe('Delete?');

      refreshAll();
      expect(events).toEqual(['calibox:refresh']);
    });

    defaultStore.set(toastsAtom, []);
    defaultStore.set(confirmAtom, null);
  });

  it('matches brandIcon across English, CJK, and word-boundary rules and renders SVGs', () => {
    const matched = [
      'Claude',
      'OpenAI',
      'Gemini',
      'Microsoft',
      'Google',
      'Telegram',
      'B站番剧',
      '谷歌服务',
      '流媒体解锁',
      '自动选择',
      'My-Apps',
    ];
    for (const name of matched) {
      const Icon = brandIcon(name);
      expect(Icon).not.toBeNull();
      // Second call exercises cache hit
      expect(brandIcon(name)).toBe(Icon);
      const html = renderToStaticMarkup(createElement(Icon!, { size: 16 }));
      expect(html).toContain('<svg');
    }

    // Word-boundary negative checks
    expect(brandIcon('metadata-node')).toBeNull();
    expect(brandIcon('xray-node')).toBeNull();
    expect(brandIcon('香港 IPLC 01')).toBeNull();
    expect(renderToStaticMarkup(createElement(DefaultGroupIcon, { size: 16 }))).toContain('<svg');
  });

  it('renders TypeLabel, TrafficChart, and HistoryCharts (Calendar, Hours, DayBars, LineView)', () => {
    const store = createStore();
    store.set(appSettingsAtom, { ...DEFAULT_SETTINGS, language: 'en-US' });
    store.set(trafficHistoryAtom, [
      { up: 1024, down: 20480 },
      { up: 4096, down: 102400 },
      { up: 2048, down: 51200 },
    ]);

    for (const type of ['Selector', 'URLTest', 'VLESS', 'ADTP', 'AnyTLS', 'WireGuard', undefined]) {
      const html = renderToStaticMarkup(
        createElement(Provider, { store }, createElement(TypeLabel, { type })),
      );
      expect(html).toContain('<span class="clip">');
    }

    const trafficHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(TrafficChart)),
    );
    expect(trafficHtml).toContain('<svg');
    expect(trafficHtml).toContain('var(--download)');
    expect(trafficHtml).toContain('var(--upload)');

    const points: HistoryPoint[] = [
      { start: '2026-06-01T00:00:00Z', upload: 1024 * 1024, download: 5 * 1024 * 1024, connections: 12 },
      { start: '2026-06-02T03:00:00Z', upload: 2 * 1024 * 1024, download: 18 * 1024 * 1024, connections: 40 },
    ];

    const calHtml = renderToStaticMarkup(
      createElement(
        Provider,
        { store },
        createElement(CalendarView, {
          month: '2026-06',
          points,
          today: '2026-06-15',
          selected: '2026-06-02',
          onSelect: () => {},
        }),
      ),
    );
    expect(calHtml).toContain('hist-calendar');
    expect(calHtml).toContain('aria-pressed="true"');

    const hoursHtml = renderToStaticMarkup(
      createElement(
        Provider,
        { store },
        createElement(HoursView, {
          from: '2026-06-01',
          to: '2026-06-03',
          points,
          selected: '2026-06-02T03:00:00Z',
          onSelect: () => {},
        }),
      ),
    );
    expect(hoursHtml).toContain('hist-hours');

    const barsHtml = renderToStaticMarkup(
      createElement(
        Provider,
        { store },
        createElement(DayBars, {
          date: '2026-06-02',
          points,
        }),
      ),
    );
    expect(barsHtml).toContain('hist-bars');

    const lineHtml = renderToStaticMarkup(
      createElement(
        Provider,
        { store },
        createElement(LineView, {
          points,
          step: '1d',
          onSelect: () => {},
        }),
      ),
    );
    expect(lineHtml).toContain('hist-line');
    expect(lineHtml).toContain('path down');

    // NodeName region flag vs brand icon vs showRegionFlags=false
    const hkNodeHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(NodeName, { name: '🇭🇰 香港 01' })),
    );
    expect(hkNodeHtml).toContain('/flags/HK.svg');
    expect(hkNodeHtml).toContain('香港 01');
    expect(hkNodeHtml).not.toContain('🇭🇰');

    const groupBrandHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(NodeName, { name: 'OpenAI', group: true })),
    );
    expect(groupBrandHtml).toContain('<svg');
    expect(groupBrandHtml).toContain('OpenAI');

    store.set(appSettingsAtom, { ...DEFAULT_SETTINGS, showRegionFlags: false });
    const noFlagHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(NodeName, { name: '🇭🇰 香港 01' })),
    );
    expect(noFlagHtml).not.toContain('/flags/HK.svg');
    expect(noFlagHtml).toContain('🇭🇰 香港 01');

    // Shared UI primitives (Button, Switch, Segmented, Tag, Empty)
    const uiHtml = renderToStaticMarkup(
      createElement(
        'div',
        null,
        createElement(Button, { kind: 'primary', small: true }, 'Run'),
        createElement(Switch, { checked: true, label: 'TUN', onChange: () => {} }),
        createElement(Segmented, {
          value: 'rule',
          label: 'Mode',
          options: [
            { value: 'rule', label: 'Rule' },
            { value: 'global', label: 'Global' },
          ],
          onChange: () => {},
        }),
        createElement(Tag, { tone: 'success' }, 'Ready'),
        createElement(Empty, { title: 'No data', hint: 'Try refreshing' }),
      ),
    );
    expect(uiHtml).toContain('btn primary small');
    expect(uiHtml).toContain('role="switch"');
    expect(uiHtml).toContain('aria-checked="true"');
    expect(uiHtml).toContain('tag success');
    expect(uiHtml).toContain('No data');
  });

  it('renders startup geodata download progress inline on Home and deduplicates ToastHost', () => {
    const store = createStore();
    store.set(appSettingsAtom, { ...DEFAULT_SETTINGS, language: 'en-US' });
    store.set(activeTabAtom, 'overview');
    store.set(profilesAtom, [
      {
        id: 'p1',
        name: 'Default',
        kind: 'local',
        active: true,
        url: null,
        downloadProxy: { mode: 'direct' },
        updateIntervalHours: 24,
        autoUpdate: false,
        updatedAt: '2026-12-28T00:00:00Z',
        subscriptionInfo: null,
      },
    ]);

    // 1. Connecting state (received=0, total=0) puts NotRunning into Starting + indeterminate bar
    store.set(coreStatusAtom, { ...DEFAULT_CORE_STATUS, state: 'starting' });
    store.set(geodataDownloadAtom, { name: 'geosite.dat', received: 0, total: 0 });
    const connectingHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(NotRunning)),
    );
    expect(connectingHtml).toContain('Starting…');
    expect(connectingHtml).toContain('geosite.dat');
    expect(connectingHtml).toContain('Connecting…');
    expect(connectingHtml).not.toContain('aria-valuenow=');
    expect(connectingHtml).toContain('Please wait…');

    // ToastHost hides duplicate floating toast while inline Home card is shown
    const hiddenToastHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(ToastHost)),
    );
    expect(hiddenToastHtml).not.toContain('geosite.dat');

    // 2. Determinate streaming state (received=5 MiB, total=10 MiB -> 50%)
    store.set(geodataDownloadAtom, {
      name: 'geoip.dat',
      received: 5 * 1024 * 1024,
      total: 10 * 1024 * 1024,
    });
    const streamingHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(NotRunning)),
    );
    expect(streamingHtml).toContain('geoip.dat');
    expect(streamingHtml).toContain('50%');
    expect(streamingHtml).toContain('aria-valuenow="50"');
    expect(streamingHtml).toContain('transform:scaleX(0.5)');

    // Switching to another tab shows the floating ToastHost progress card
    store.set(activeTabAtom, 'settings');
    const shownToastHtml = renderToStaticMarkup(
      createElement(Provider, { store }, createElement(ToastHost)),
    );
    expect(shownToastHtml).toContain('geoip.dat');
    expect(shownToastHtml).toContain('50%');

    // Indeterminate streaming with unknown Content-Length (received > 0, total === 0)
    const unknownTotalHtml = renderToStaticMarkup(
      createElement(
        Provider,
        { store },
        createElement(GeodataProgressView, {
          geodata: { name: 'ASN.mmdb', received: 2 * 1024 * 1024, total: 0 },
        }),
      ),
    );
    expect(unknownTotalHtml).toContain('ASN.mmdb');
    expect(unknownTotalHtml).not.toContain('aria-valuenow=');
    expect(unknownTotalHtml).not.toContain('%');
  });
});
