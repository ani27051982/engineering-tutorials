/**
 * End-to-end tests for auth.
 *
 * @author Animesh Kumar Dubey
 */
import { expect, test } from '@playwright/test';

async function signIn(page: import('@playwright/test').Page, email: string, password: string) {
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign in' }).click();
}

test('the dashboard is protected', async ({ page }) => {
  await page.goto('/dashboard');
  await expect(page).toHaveURL(/\/login$/);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Sign in');
});

test('shows field errors before talking to the server', async ({ page }) => {
  await page.goto('/login');
  await signIn(page, 'not-an-email', 'short');
  await expect(page.getByTestId('email-error')).toHaveText('Enter a valid email');
  await expect(page.getByTestId('password-error')).toHaveText('Password must be at least 8 characters');
  await expect(page).toHaveURL(/\/login$/);
});

test('rejects wrong credentials', async ({ page }) => {
  await page.goto('/login');
  await signIn(page, 'demo@example.com', 'WrongPass1');
  await expect(page.getByRole('alert')).toHaveText('Invalid email or password');
});

test('signs in, shows stats, survives a reload and signs out', async ({ page }) => {
  await page.goto('/login');
  await signIn(page, '  DEMO@example.com ', 'Passw0rd!');
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByTestId('welcome')).toHaveText('Welcome, Demo User');
  await expect(page.getByTestId('stat-revenue')).toHaveText('$1,080.82');
  await expect(page.getByTestId('stat-orders')).toHaveText('12');
  await expect(page.getByTestId('stat-average')).toHaveText('$90.06');
  await expect(page.getByTestId('stat-top-category')).toHaveText('electronics');
  await expect(page.getByTestId('category-row')).toHaveCount(4);
  await expect(page.getByTestId('category-row').first()).toContainText('electronics');
  await expect(page.getByTestId('category-row').first()).toContainText('$609.95');

  await page.reload();
  await expect(page.getByTestId('welcome')).toHaveText('Welcome, Demo User');

  await page.getByRole('button', { name: 'Sign out' }).click();
  await expect(page).toHaveURL(/\/login$/);
  await page.goto('/dashboard');
  await expect(page).toHaveURL(/\/login$/);
});
