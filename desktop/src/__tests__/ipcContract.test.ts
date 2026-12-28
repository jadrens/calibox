import { describe, expect, it } from 'bun:test';
import { readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { DEFAULT_CORE_STATUS, DEFAULT_SETTINGS } from '~/store/app';
import { TAURI_EVENTS } from '~/types/ipc';

const DESKTOP_ROOT = resolve(import.meta.dir, '../..');
const SRC_ROOT = join(DESKTOP_ROOT, 'src');
const RUST_SRC_ROOT = join(DESKTOP_ROOT, 'src-tauri', 'src');

function collectFiles(dir: string, ext: string): string[] {
  const out: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...collectFiles(full, ext));
    } else if (entry.isFile() && entry.name.endsWith(ext)) {
      out.push(full);
    }
  }
  return out;
}

describe('Desktop Tauri IPC & state contract', () => {
  it('keeps frontend invoke() commands in 1-to-1 sync with Rust tauri::generate_handler![]', () => {
    const tauriTs = readFileSync(join(SRC_ROOT, 'api', 'tauri.ts'), 'utf8');
    const frontendCommands = new Set<string>();
    for (const match of tauriTs.matchAll(/\binvoke(?:<[^>]+>)?\(\s*'([a-z0-9_]+)'/g)) {
      frontendCommands.add(match[1]);
    }

    const libRs = readFileSync(join(RUST_SRC_ROOT, 'lib.rs'), 'utf8');
    const handlerBlock = libRs.match(/tauri::generate_handler!\[([\s\S]*?)\]/);
    expect(handlerBlock).not.toBeNull();

    const rustRegistered = new Set<string>();
    for (const match of (handlerBlock?.[1] ?? '').matchAll(/commands::[a-z_]+::([a-z0-9_]+)/g)) {
      rustRegistered.add(match[1]);
    }

    expect(frontendCommands.size).toBeGreaterThanOrEqual(50);
    expect([...frontendCommands].sort()).toEqual([...rustRegistered].sort());
  });

  it('registers every #[tauri::command] function defined in src-tauri/src/commands/', () => {
    const libRs = readFileSync(join(RUST_SRC_ROOT, 'lib.rs'), 'utf8');
    const handlerBlock = libRs.match(/tauri::generate_handler!\[([\s\S]*?)\]/)?.[1] ?? '';
    const registered = new Set<string>();
    for (const match of handlerBlock.matchAll(/commands::[a-z_]+::([a-z0-9_]+)/g)) {
      registered.add(match[1]);
    }

    const declared = new Set<string>();
    for (const file of collectFiles(join(RUST_SRC_ROOT, 'commands'), '.rs')) {
      const src = readFileSync(file, 'utf8');
      for (const match of src.matchAll(/#\[tauri::command\]\s*pub\s+(?:async\s+)?fn\s+([a-z0-9_]+)/g)) {
        declared.add(match[1]);
      }
    }

    expect(declared.size).toBe(registered.size);
    expect([...declared].sort()).toEqual([...registered].sort());
  });

  it('keeps TAURI_EVENTS in 1-to-1 sync with Rust .emit(...) event names and tauriApi listeners', () => {
    const frontendEvents = new Set<string>(Object.values(TAURI_EVENTS));
    const rustEvents = new Set<string>();

    for (const file of collectFiles(RUST_SRC_ROOT, '.rs')) {
      const raw = readFileSync(file, 'utf8');
      // Strip #[cfg(test)] blocks so test-only assertions do not pollute production emits
      const prod = raw.split('#[cfg(test)]')[0];
      for (const match of prod.matchAll(/\.emit\(\s*"([a-z0-9-]+)"/g)) {
        rustEvents.add(match[1]);
      }
    }

    expect([...frontendEvents].sort()).toEqual([...rustEvents].sort());

    const tauriTs = readFileSync(join(SRC_ROOT, 'api', 'tauri.ts'), 'utf8');
    for (const key of Object.keys(TAURI_EVENTS)) {
      expect(tauriTs.includes(`TAURI_EVENTS.${key}`)).toBe(true);
    }
  });

  it('aligns DEFAULT_SETTINGS and DEFAULT_CORE_STATUS with Rust state.rs defaults', () => {
    const stateRs = readFileSync(join(RUST_SRC_ROOT, 'state.rs'), 'utf8');

    expect(stateRs).toContain(`language: "${DEFAULT_SETTINGS.language}"`);
    expect(stateRs).toContain(`theme_mode: "${DEFAULT_SETTINGS.themeMode}"`);
    expect(stateRs).toContain(`accent_preset: "${DEFAULT_SETTINGS.accentPreset}"`);
    expect(stateRs).toContain(`controller_host: "${DEFAULT_SETTINGS.controllerHost}"`);
    expect(stateRs).toContain(`controller_port: ${DEFAULT_SETTINGS.controllerPort}`);
    expect(stateRs).toContain(`system_proxy_mode: "${DEFAULT_SETTINGS.systemProxyMode}"`);
    expect(stateRs).toContain(`system_proxy_bypass: "${DEFAULT_SETTINGS.systemProxyBypass}"`);
    expect(stateRs).toContain(`file_name: "${DEFAULT_SETTINGS.webdav.fileName}"`);
    expect(stateRs).toContain(`proxy_port: ${DEFAULT_CORE_STATUS.proxyPort}`);
  });

  it('keeps file dialog permissions off the webview capability', () => {
    const cap = JSON.parse(
      readFileSync(join(DESKTOP_ROOT, 'src-tauri', 'capabilities', 'default.json'), 'utf8'),
    ) as { permissions: string[] };
    expect(cap.permissions).not.toContain('dialog:allow-open');
    expect(cap.permissions).not.toContain('dialog:allow-save');
  });

  it('passes WebView2 path via environment variable and applies folder ACL in setup.iss', () => {
    const iss = readFileSync(join(DESKTOP_ROOT, 'src-tauri', 'windows', 'setup.iss'), 'utf8');
    expect(iss).toContain("SetEnvironmentVariable('CALIBOX_WEBVIEW2_SETUP', Setup)");
    expect(iss).toContain('-LiteralPath $env:CALIBOX_WEBVIEW2_SETUP');
    expect(iss).not.toContain("-LiteralPath ''' + Setup");
    expect(iss).toContain('icacls.exe');
    expect(iss).not.toContain("ExpandConstant('{commonpf}')");
  });
});
