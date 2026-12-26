import { describe, expect, it } from 'bun:test';
import { createStore, Provider } from 'jotai';
import { renderToString } from 'react-dom/server';
import { createElement } from 'react';
import { useI18n } from '~/i18n';
import {
  apiConfigAtom,
  appSettingsAtom,
  controllerConfigAtom,
  coreStatusAtom,
  DEFAULT_CORE_STATUS,
  DEFAULT_SETTINGS,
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
    expect(captured[0].tr).toBe(captured[1].tr);
    expect(captured[0].tr('概览', 'Overview')).toBe('概览');
  });
});
