/// <reference types="vitest" />
//
// Author: Animesh Kumar Dubey
import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';

/**
 * React Fast Refresh (what @vitejs/plugin-react normally gives you) needs
 * React 16.9 or later. With React 15 an edited component would silently
 * keep its old code on screen, so in the dev server every edit reloads the
 * whole page instead. Build and tests are unaffected.
 */
function fullReloadOnEdit(): Plugin {
  return {
    name: 'react15-full-reload',
    apply: 'serve',
    handleHotUpdate({ server }) {
      server.ws.send({ type: 'full-reload' });
      return [];
    },
  };
}

/**
 * One config for the dev server, the production build and Vitest.
 *
 * React 15 code used the *classic* JSX runtime: `<div />` compiles to
 * `React.createElement('div')`, so every file with JSX must
 * `import React from 'react'`. (15.7.0 also ships `react/jsx-runtime`, back-
 * ported in October 2020; we keep the runtime React 15 apps were written with.)
 */
export default defineConfig({
  plugins: [react({ jsxRuntime: 'classic' }), fullReloadOnEdit()],
  server: { port: 5173 },
  build: { outDir: 'dist', sourcemap: true },
  test: {
    // The synced regression suite calls describe/it/expect without importing them.
    globals: true,
    environment: 'jsdom',
    setupFiles: ['./tests/setup.ts'],
    include: ['tests/**/*.{test,spec}.{ts,tsx}'],
    // The machine is shared: never more than two test workers.
    pool: 'forks',
    poolOptions: { forks: { minForks: 1, maxForks: 2 } },
    // `npm run test:coverage` (CI): line coverage of src/ over all three suites.
    coverage: {
      provider: 'v8',
      include: ['src/**/*.{ts,tsx}'],
      exclude: ['src/**/*.d.ts'],
      reporter: ['text-summary', 'json-summary', 'lcovonly'],
      reportsDirectory: 'coverage',
    },
  },
});
