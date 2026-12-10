import { afterEach, beforeEach, describe, expect, it } from 'bun:test';
import { createStore, getDefaultStore } from 'jotai';
import {
  appSettingsAtom,
  controllerConfigAtom,
  coreStatusAtom,
  DEFAULT_APP_SETTINGS,
  DEFAULT_CONTROLLER_CONFIG,
  DEFAULT_CORE_STATUS,
  dismissToast,
  notify,
  toastsAtom,
} from './app';
import type { ControllerConfig } from '~/types/ipc';

describe('controllerConfigAtom', () => {
  it('falls back to coreStatus.controller when manualController is absent or has port <= 0', () => {
    const store = createStore();
    expect(store.get(controllerConfigAtom)).toEqual(DEFAULT_CONTROLLER_CONFIG);

    const coreController: ControllerConfig = {
      host: '127.0.0.1',
      port: 9095,
      secret: 'core-sec',
      source: 'managed',
    };
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: coreController,
    });
    expect(store.get(controllerConfigAtom)).toEqual(coreController);

    store.set(appSettingsAtom, {
      ...DEFAULT_APP_SETTINGS,
      manualController: {
        host: '192.168.1.2',
        port: 0,
        secret: 'ignored',
        source: 'manual',
      },
    });
    expect(store.get(controllerConfigAtom)).toEqual(coreController);
  });

  it('prefers manualController when manualController.port > 0', () => {
    const store = createStore();
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: {
        host: '127.0.0.1',
        port: 9095,
        secret: 'core-sec',
        source: 'managed',
      },
    });

    const manual: ControllerConfig = {
      host: '10.0.0.5',
      port: 9999,
      secret: 'manual-sec',
      source: 'manual',
    };
    store.set(appSettingsAtom, {
      ...DEFAULT_APP_SETTINGS,
      manualController: manual,
    });

    expect(store.get(controllerConfigAtom)).toEqual(manual);
  });

  it('falls back to DEFAULT_CONTROLLER_CONFIG if coreStatus.controller is missing', () => {
    const store = createStore();
    store.set(coreStatusAtom, {
      ...DEFAULT_CORE_STATUS,
      controller: undefined as unknown as ControllerConfig,
    });
    expect(store.get(controllerConfigAtom)).toEqual(DEFAULT_CONTROLLER_CONFIG);
  });
});

describe('toast notifications', () => {
  const originalWindowDescriptor = Object.getOwnPropertyDescriptor(globalThis, 'window');
  let scheduledTimers: Array<{ delay: number; fn: () => void }> = [];

  beforeEach(() => {
    scheduledTimers = [];
    Object.defineProperty(globalThis, 'window', {
      configurable: true,
      writable: true,
      value: {
        setTimeout: (fn: () => void, delay = 0) => {
          scheduledTimers.push({ delay, fn });
          return scheduledTimers.length;
        },
      },
    });
    getDefaultStore().set(toastsAtom, []);
  });

  afterEach(() => {
    getDefaultStore().set(toastsAtom, []);
    if (originalWindowDescriptor) {
      Object.defineProperty(globalThis, 'window', originalWindowDescriptor);
    } else {
      Reflect.deleteProperty(globalThis, 'window');
    }
  });

  it('adds toasts via notify and removes by id via dismissToast', () => {
    const store = getDefaultStore();
    notify('Profile updated', 'success');
    notify('Fallback warning');

    const toasts = store.get(toastsAtom);
    expect(toasts).toHaveLength(2);
    expect(toasts[0].message).toBe('Profile updated');
    expect(toasts[0].kind).toBe('success');
    expect(typeof toasts[0].id).toBe('number');
    expect(toasts[1].message).toBe('Fallback warning');
    expect(toasts[1].kind).toBe('info');
    expect(toasts[1].id).toBeGreaterThan(toasts[0].id);

    dismissToast(toasts[0].id);
    expect(store.get(toastsAtom)).toEqual([toasts[1]]);
  });

  it('caps retained toasts at 5 and auto-dismisses when timer fires', () => {
    const store = getDefaultStore();
    for (let i = 1; i <= 6; i++) {
      notify(`Toast ${i}`, 'error');
    }

    const active = store.get(toastsAtom);
    expect(active).toHaveLength(5);
    expect(active.map((t) => t.message)).toEqual([
      'Toast 2',
      'Toast 3',
      'Toast 4',
      'Toast 5',
      'Toast 6',
    ]);
    expect(scheduledTimers).toHaveLength(6);
    expect(scheduledTimers[0].delay).toBe(3400);

    // Firing the timer for Toast 2 removes only Toast 2
    scheduledTimers[1].fn();
    expect(store.get(toastsAtom).map((t) => t.message)).toEqual([
      'Toast 3',
      'Toast 4',
      'Toast 5',
      'Toast 6',
    ]);
  });
});
