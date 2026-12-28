import { plugin } from 'bun';
import { readFileSync } from 'node:fs';
import { ensureLanguage } from '~/i18n';

await ensureLanguage('zh-CN');

// Polyfill Vite's compile-time `import.meta.glob(...)` when running under `bun test`
// without altering Vite's production AST transform in `NodeName.tsx`.
plugin({
  name: 'vite-import-meta-glob-test-shim',
  setup(build) {
    build.onLoad({ filter: /NodeName\.tsx$/ }, ({ path }) => {
      const source = readFileSync(path, 'utf8');
      const stubFlags = JSON.stringify(
        Object.fromEntries(
          ['HK', 'TW', 'JP', 'SG', 'US', 'DE', 'GB'].map((cc) => [
            `/node_modules/country-flag-icons/3x2/${cc}.svg`,
            `/flags/${cc}.svg`,
          ]),
        ),
      );
      const contents = source.replace(
        /import\.meta\.glob<string>\([\s\S]*?\);/,
        `${stubFlags} as Record<string, string>;`,
      );
      return { contents, loader: 'tsx' };
    });
  },
});
