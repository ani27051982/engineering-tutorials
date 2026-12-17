/**
 * End-to-end tests for todos.
 *
 * @author Animesh Kumar Dubey
 */
import { expect, test } from '@playwright/test';

test.beforeEach(async ({ page }) => {
  await page.goto('/todos');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Todos');
});

async function add(page: import('@playwright/test').Page, title: string) {
  await page.getByTestId('todo-input').fill(title);
  await page.getByRole('button', { name: 'Add', exact: true }).click();
}

test('adds todos with the button and with Enter', async ({ page }) => {
  await add(page, 'Buy milk');
  await page.getByTestId('todo-input').fill('  Walk the dog  ');
  await page.getByTestId('todo-input').press('Enter');
  await expect(page.getByTestId('todo-title')).toHaveText(['Buy milk', 'Walk the dog']);
  await expect(page.getByTestId('todo-remaining')).toHaveText('2 items left');
  await expect(page.getByTestId('todo-input')).toHaveValue('');
});

test('rejects a blank title', async ({ page }) => {
  await add(page, '   ');
  await expect(page.getByRole('alert')).toHaveText('Title is required');
  await expect(page.getByTestId('todo-item')).toHaveCount(0);
  await add(page, 'Real task');
  await expect(page.getByRole('alert')).toHaveCount(0);
});

test('toggles, filters and clears completed', async ({ page }) => {
  for (const t of ['a', 'b', 'c']) await add(page, t);
  await page.getByRole('checkbox', { name: 'Toggle b' }).check();
  await expect(page.getByTestId('todo-item').nth(1)).toHaveClass(/\bdone\b/);
  await expect(page.getByTestId('todo-remaining')).toHaveText('2 items left');

  await page.getByRole('button', { name: 'Active', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Active', exact: true })).toHaveAttribute('aria-pressed', 'true');
  await expect(page.getByTestId('todo-title')).toHaveText(['a', 'c']);
  await page.getByRole('button', { name: 'Completed', exact: true }).click();
  await expect(page.getByTestId('todo-title')).toHaveText(['b']);
  await page.getByRole('button', { name: 'All', exact: true }).click();

  await page.getByRole('button', { name: 'Clear completed' }).click();
  await expect(page.getByTestId('todo-title')).toHaveText(['a', 'c']);
});

test('deletes a todo', async ({ page }) => {
  await add(page, 'keep');
  await add(page, 'drop');
  await page.getByRole('button', { name: 'Delete drop' }).click();
  await expect(page.getByTestId('todo-title')).toHaveText(['keep']);
  await expect(page.getByTestId('todo-remaining')).toHaveText('1 item left');
});
