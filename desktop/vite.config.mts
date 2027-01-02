import { resolve } from 'node:path';
import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '~': resolve(__dirname, 'src'),
    },
  },
  css: {
    postcss: {
      plugins: [
        {
          postcssPlugin: 'own-fonts',
          Declaration: {
            // The files are here at once, so never show another font first.
            'font-display': (rule) => {
              if (rule.value !== 'block') rule.value = 'block';
            },
          },
        },
      ],
    },
  },
  clearScreen: false,
  server: {
    port: 1420,
    strictPort: true,
    watch: {
      ignored: ['**/src-tauri/**'],
    },
  },
  build: {
    target: 'es2022',
    outDir: 'dist',
    emptyOutDir: true,
  },
});
