import { describe, expect, it } from 'bun:test';
import { createStore, Provider } from 'jotai';
import { renderToString } from 'react-dom/server';
import { createElement } from 'react';
import { useI18n } from '~/i18n';
import {
  apiConfigAtom,
  appSettingsAtom,
  checkCoreUpdatesAtom,
  controllerConfigAtom,
  coreStatusAtom,
  DEFAULT_CORE_STATUS,
  DEFAULT_SETTINGS,
  foldRelayNodesAtom,
  showRegionFlagsAtom,
} from '~/store/app';

describe('initialization and state referential stability (regression)', () => {
  it('keeps controllerConfigAtom and apiConfigAtom referentially identical across fresh CoreStatus clones', () => {
    const store = createStore();
    const firstController = store.get(controllerConfigAtom);
    const firstApi = store.get(apiConfigAtom);

    // Simulate repeated un-memoized get_core_status responses (without ?stable)
    for (let i = 0; i < 50; i++) {
      store.set(coreStatusAtom, {
        ...DEFAULT_CORE_STATUS,
        state: 'running',
        uptimeSecs: 100 + i,
        controller: {
          host: '127.0.0.1',
          port: 9090,
          secret: '',
          useTls: false,
          source: 'profile',
        },
      });
      expect(store.get(controllerConfigAtom)).toBe(firstController);
      expect(store.get(apiConfigAtom)).toBe(firstApi);
    }

    // Changing port produces a new apiConfig reference exactly once
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: { ...DEFAULT_CORE_STATUS.controller, port: 19090 },
    });
    const updatedApi = store.get(apiConfigAtom);
    expect(updatedApi).not.toBe(firstApi);
    expect(updatedApi.baseURL).toBe('http://127.0.0.1:19090');
  });

  it('memoizes useI18n translator across renders when language is unchanged', () => {
    const store = createStore();
    store.set(appSettingsAtom, { ...DEFAULT_SETTINGS, language: 'zh-CN' });
    const captured: Array<ReturnType<typeof useI18n>> = [];
    function Probe() {
      captured.push(useI18n());
      return null;
    }
    renderToString(createElement(Provider, { store }, createElement(Probe)));
    renderToString(createElement(Provider, { store }, createElement(Probe)));
    expect(captured[0].t).toBe(captured[1].t);
    expect(captured[0].t('Settings')).toBe('设置');
  });

  it('isolates narrow setting selector atoms from unrelated appSettingsAtom updates', () => {
    const store = createStore();
    let flagNotifies = 0;
    let foldNotifies = 0;
    let updateNotifies = 0;
    const unsubFlag = store.sub(showRegionFlagsAtom, () => flagNotifies++);
    const unsubFold = store.sub(foldRelayNodesAtom, () => foldNotifies++);
    const unsubUpdate = store.sub(checkCoreUpdatesAtom, () => updateNotifies++);

    try {
      store.set(appSettingsAtom, {
        ...DEFAULT_SETTINGS,
        systemProxyEnabled: true,
        windowGeometry: { x: 100, y: 80, width: 1200, height: 800, maximized: false },
      });
      expect([flagNotifies, foldNotifies, updateNotifies]).toEqual([0, 0, 0]);

      store.set(appSettingsAtom, {
        ...store.get(appSettingsAtom),
        showRegionFlags: false,
      });
      expect([flagNotifies, foldNotifies, updateNotifies]).toEqual([1, 0, 0]);
      expect(store.get(showRegionFlagsAtom)).toBe(false);
    } finally {
      unsubFlag();
      unsubFold();
      unsubUpdate();
    }
  });
});
