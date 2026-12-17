/**
 * Shared end-to-end suite for every frontend app.
 *
 * Run it against one app with `APP=angular/v17 npx playwright test`, or from the
 * app's folder with `make test-e2e`. The app must already be built: each app's
 * `serve:e2e` npm script serves its production build on $PORT, and its
 * `e2e.json` says what the pages call it (`{"title": "Angular 17"}`).
 *
 * @author Animesh Kumar Dubey
 */
import { defineConfig, devices } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const app = process.env.APP;
if (!app) throw new Error('Set APP to an app folder under frontend/, e.g. APP=react/v19');

const appDir = resolve(__dirname, '..', app);
const meta = JSON.parse(readFileSync(resolve(appDir, 'e2e.json'), 'utf8')) as { title: string };
process.env.APP_TITLE = meta.title;

const port = Number(process.env.PORT || 4400);

export default defineConfig({
  testDir: './tests',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['github']] : 'list',
  use: {
    baseURL: `http://localhost:${port}`,
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: 'npm run serve:e2e',
    cwd: appDir,
    url: `http://localhost:${port}/`,
    // SERVER_NODE_DIR lets CI serve an app with its own Node version (from
    // .nvmrc) while Playwright itself runs on Node 22.
    env: {
      PORT: String(port),
      ...(process.env.SERVER_NODE_DIR ? { PATH: `${process.env.SERVER_NODE_DIR}:${process.env.PATH}` } : {}),
    },
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },
});
