import { describe, expect, it } from 'bun:test';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { preloadTab, shouldSurfaceRuntimeCoreFailure } from '~/app/AppShell';
import { NAV } from '~/app/Sidebar';
import { preloadNodeSheet } from '~/pages/Home';
import { preloadStatsHistory } from '~/pages/Stats';
import { computeThemeTokens } from '~/styles/palette';

const DESKTOP_ROOT = resolve(import.meta.dir, '../..');
const SRC_ROOT = join(DESKTOP_ROOT, 'src');
const RUST_ROOT = join(DESKTOP_ROOT, 'src-tauri', 'src');

function collectAllFiles(dir: string, exts: string[], skipDir?: string): string[] {
  const out: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (skipDir && entry.name === skipDir) continue;
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      out.push(...collectAllFiles(full, exts, skipDir));
    } else if (entry.isFile() && exts.some((e) => entry.name.endsWith(e))) {
      out.push(full);
    }
  }
  return out;
}

function resolveModule(fromFile: string, spec: string): string | null {
  let base: string;
  if (spec.startsWith('~/')) {
    base = join(SRC_ROOT, spec.slice(2));
  } else if (spec.startsWith('.')) {
    base = resolve(dirname(fromFile), spec);
  } else {
    return null;
  }

  for (const candidate of [
    base,
    `${base}.ts`,
    `${base}.tsx`,
    `${base}.css`,
    join(base, 'index.ts'),
    join(base, 'index.tsx'),
  ]) {
    if (existsSync(candidate) && !candidate.endsWith('/')) {
      try {
        if (!readdirSync(candidate)) return candidate;
      } catch {
        return candidate;
      }
    }
  }
  return null;
}

function extractImports(src: string): string[] {
  const specs: string[] = [];
  for (const match of src.matchAll(/\bfrom\s+['"]([^'"]+)['"]/g)) {
    specs.push(match[1]);
  }
  for (const match of src.matchAll(/\bimport\s+['"]([^'"]+)['"]/g)) {
    specs.push(match[1]);
  }
  for (const match of src.matchAll(/\bimport\(\s*['"]([^'"]+)['"]\s*\)/g)) {
    specs.push(match[1]);
  }
  return specs;
}

describe('Codebase architecture, dead-file, and CSS token contracts', () => {
  it('has zero dead/unreachable source files starting from src/main.tsx', () => {
    const allProdFiles = new Set(
      collectAllFiles(SRC_ROOT, ['.ts', '.tsx', '.css'], '__tests__').filter(
        (f) => !f.endsWith('vite-env.d.ts'),
      ),
    );

    const entry = join(SRC_ROOT, 'main.tsx');
    const visited = new Set<string>();
    const queue: string[] = [entry];

    while (queue.length > 0) {
      const cur = queue.pop()!;
      if (visited.has(cur)) continue;
      visited.add(cur);
      if (!cur.endsWith('.ts') && !cur.endsWith('.tsx')) continue;

      const content = readFileSync(cur, 'utf8');
      for (const spec of extractImports(content)) {
        const target = resolveModule(cur, spec);
        if (target && !visited.has(target)) {
          queue.push(target);
        }
      }
    }

    const deadFiles = [...allProdFiles]
      .filter((f) => !visited.has(f))
      .map((f) => relative(SRC_ROOT, f));
    expect(deadFiles).toEqual([]);
  });

  it('defines every CSS custom property var(--...) in theme.css or palette.ts', () => {
    const definedVars = new Set<string>();

    const themeCss = readFileSync(join(SRC_ROOT, 'styles', 'theme.css'), 'utf8');
    for (const match of themeCss.matchAll(/(--[a-z0-9-]+)\s*:/gi)) {
      definedVars.add(match[1]);
    }

    for (const tokenKey of Object.keys(computeThemeTokens('calibox', false))) {
      const cssVar = `--${tokenKey.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`;
      definedVars.add(cssVar);
    }

    // Inline dynamic custom properties set via style={{ '--x': ... }}
    const files = collectAllFiles(SRC_ROOT, ['.css', '.ts', '.tsx'], '__tests__');
    for (const f of files) {
      const src = readFileSync(f, 'utf8');
      for (const match of src.matchAll(/['"](--[a-z0-9-]+)['"]\s*[:,]/gi)) {
        definedVars.add(match[1]);
      }
    }

    const undefinedUsages: string[] = [];
    for (const f of files) {
      const src = readFileSync(f, 'utf8');
      for (const match of src.matchAll(/var\(\s*(--[a-z0-9-]+)/gi)) {
        const name = match[1];
        if (!definedVars.has(name)) {
          undefinedUsages.push(`${relative(SRC_ROOT, f)}: ${name}`);
        }
      }
    }

    expect(undefinedUsages).toEqual([]);
  });

  it('enforces unidirectional import layering for types/ and utils/', () => {
    const violations: string[] = [];
    const lowLevelFiles = [
      ...collectAllFiles(join(SRC_ROOT, 'types'), ['.ts', '.tsx']),
      ...collectAllFiles(join(SRC_ROOT, 'utils'), ['.ts', '.tsx']),
    ];

    for (const file of lowLevelFiles) {
      const src = readFileSync(file, 'utf8');
      for (const spec of extractImports(src)) {
        const resolved = resolveModule(file, spec);
        if (!resolved) continue;
        const rel = relative(SRC_ROOT, resolved);
        if (
          rel.startsWith('pages/') ||
          rel.startsWith('components/') ||
          rel.startsWith('app/') ||
          rel.startsWith('api/')
        ) {
          violations.push(`${relative(SRC_ROOT, file)} imports higher-layer ${rel}`);
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it('keeps AppShell PAGES table aligned with Sidebar NAV and Ctrl+1..9 shortcuts', () => {
    const shellSrc = readFileSync(join(SRC_ROOT, 'app', 'AppShell.tsx'), 'utf8');
    const pagesBlock = shellSrc.match(/const PAGES:\s*Record<AppTab,\s*ComponentType>\s*=\s*\{([\s\S]*?)\};/);
    expect(pagesBlock).not.toBeNull();
    const pageIds = [...(pagesBlock?.[1] ?? '').matchAll(/^\s*([a-z]+)\s*:/gm)].map((m) => m[1]);
    const navIds = NAV.map((n) => n.id);

    expect(navIds.length).toBe(9);
    expect([...pageIds].sort()).toEqual([...navIds].sort());
  });

  it('contains zero stray git merge-conflict markers across frontend and Rust sources', () => {
    const files = [
      ...collectAllFiles(SRC_ROOT, ['.ts', '.tsx', '.css']),
      ...collectAllFiles(RUST_ROOT, ['.rs']),
    ];
    const conflictRe = /^(<<<<<<< |=======$|>>>>>>> )/m;
    const conflicted = files
      .filter((f) => conflictRe.test(readFileSync(f, 'utf8')))
      .map((f) => relative(DESKTOP_ROOT, f));
    expect(conflicted).toEqual([]);
  });

  it('keeps entry static import graph free of locale JSONs, lazy pages, and drawers while preloading cleanly', async () => {
    const extractStaticImports = (src: string): string[] => {
      const specs: string[] = [];
      for (const match of src.matchAll(/\bfrom\s+['"]([^'"]+)['"]/g)) specs.push(match[1]);
      for (const match of src.matchAll(/\bimport\s+['"]([^'"]+)['"]/g)) specs.push(match[1]);
      return specs;
    };
    const resolveWithJson = (fromFile: string, spec: string): string | null => {
      const resolved = resolveModule(fromFile, spec);
      if (resolved) return resolved;
      const base = spec.startsWith('~/')
        ? join(SRC_ROOT, spec.slice(2))
        : spec.startsWith('.')
          ? resolve(dirname(fromFile), spec)
          : null;
      return base && existsSync(`${base}.json`) ? `${base}.json` : base && existsSync(base) ? base : null;
    };

    const eager = new Set<string>();
    const queue = [join(SRC_ROOT, 'main.tsx')];
    while (queue.length > 0) {
      const cur = queue.pop()!;
      if (eager.has(cur)) continue;
      eager.add(cur);
      if (!cur.endsWith('.ts') && !cur.endsWith('.tsx')) continue;
      for (const spec of extractStaticImports(readFileSync(cur, 'utf8'))) {
        const next = resolveWithJson(cur, spec);
        if (next && !eager.has(next)) queue.push(next);
      }
    }

    const eagerRel = [...eager].map((f) => relative(SRC_ROOT, f));
    expect(eagerRel.filter((f) => f.startsWith('locales/'))).toEqual([]);
    expect(eagerRel).not.toContain('pages/Profiles.tsx');
    expect(eagerRel).not.toContain('pages/Nodes.tsx');
    expect(eagerRel).not.toContain('pages/Stats.tsx');
    expect(eagerRel).not.toContain('pages/StatsHistory.tsx');
    expect(eagerRel).not.toContain('components/NodeSheet.tsx');

    for (const { id } of NAV) {
      const first = preloadTab(id);
      expect(preloadTab(id)).toBe(first);
      const loaded = (await first) as { default?: unknown };
      expect(typeof loaded.default).toBe('function');
    }
    expect(typeof (await preloadNodeSheet()).default).toBe('function');
    expect(typeof (await preloadStatsHistory()).default).toBe('function');
  });

  it('surfaces runtime core crash alerts only after unexpected exit from a running session', () => {
    // Cold-start failure: handled inline by the Start action, no duplicate runtime crash alert
    let state = shouldSurfaceRuntimeCoreFailure(false, { state: 'starting', error: null });
    expect(state).toEqual({ nextWasRunning: false, alertError: null });
    state = shouldSurfaceRuntimeCoreFailure(state.nextWasRunning, { state: 'error', error: 'bad yaml' });
    expect(state).toEqual({ nextWasRunning: false, alertError: null });

    // Running session crashes, enters stepped backoff ('starting'), then exhausts retries ('error')
    state = shouldSurfaceRuntimeCoreFailure(false, { state: 'running', error: null });
    expect(state).toEqual({ nextWasRunning: true, alertError: null });
    state = shouldSurfaceRuntimeCoreFailure(state.nextWasRunning, { state: 'starting', error: null });
    expect(state).toEqual({ nextWasRunning: true, alertError: null });
    state = shouldSurfaceRuntimeCoreFailure(state.nextWasRunning, {
      state: 'error',
      error: 'auto-restart failed after 3 attempts',
    });
    expect(state).toEqual({
      nextWasRunning: false,
      alertError: 'auto-restart failed after 3 attempts',
    });

    // Intentional stop clears wasRunning so subsequent manual start errors do not false-trigger
    state = shouldSurfaceRuntimeCoreFailure(true, { state: 'stopping', error: null });
    expect(state).toEqual({ nextWasRunning: false, alertError: null });
  });
});
