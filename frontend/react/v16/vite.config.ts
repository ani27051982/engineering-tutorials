/// <reference types="vitest" />
//
// Author: Animesh Kumar Dubey
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

/**
 * One config for the dev server, the production build and Vitest.
 *
 * React 16 code of its time used the *classic* JSX runtime: `<div />`
 * compiles to `React.createElement('div')`, so every file with JSX must
 * `import React from 'react'`. (16.14 also supports the new automatic
 * runtime; we keep the classic one because that is what React 16 apps were
 * written with, and the switch is the React 17 lesson.)
 */
export default defineConfig({
  plugins: [react({ jsxRuntime: 'classic' })],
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
