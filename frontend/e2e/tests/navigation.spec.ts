/**
 * End-to-end tests for navigation.
 *
 * @author Animesh Kumar Dubey
 */
import { expect, test } from '@playwright/test';

const title = process.env.APP_TITLE!;

test('home page names the framework and version', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(`${title} tutorial`);
});

test('the nav reaches every lesson', async ({ page }) => {
  await page.goto('/');
  const nav = page.getByRole('navigation');
  const pages: [string, string, string][] = [
    ['Todos', '/todos', 'Todos'],
    ['Catalog', '/catalog', 'Catalog'],
    ['Sign in', '/login', 'Sign in'],
    ["What's new", '/whats-new', `What's new in ${title}`],
    ['Home', '/', `${title} tutorial`],
  ];
  for (const [link, path, heading] of pages) {
    await nav.getByRole('link', { name: link, exact: true }).click();
    await expect(page).toHaveURL(new RegExp(`${path === '/' ? '/$' : path}$`));
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(heading);
  }
});

test('deep links work (server falls back to the app)', async ({ page }) => {
  await page.goto('/catalog');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Catalog');
});

test("what's new renders a live demo", async ({ page }) => {
  await page.goto('/whats-new');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(`What's new in ${title}`);
  await expect(page.getByTestId('whatsnew-demo').first()).toBeVisible();
});
