/// <reference types="vitest" />
//
// Author: Animesh Kumar Dubey
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

/**
 * One config for the dev server, the production build and Vitest.
 *
 * React 18 uses the automatic JSX runtime (the plugin's default), so
 * components do not import React just to write JSX.
 */
export default defineConfig({
  plugins: [react()],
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
