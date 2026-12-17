/**
 * End-to-end tests for catalog.
 *
 * @author Animesh Kumar Dubey
 */
import { expect, test } from '@playwright/test';

test.beforeEach(async ({ page }) => {
  await page.goto('/catalog');
  await expect(page.getByTestId('product')).toHaveCount(12);
});

test('lists products sorted by name with formatted prices', async ({ page }) => {
  await expect(page.getByTestId('product-name').first()).toHaveText('Building Blocks Set');
  await expect(page.getByTestId('product').first().getByTestId('product-price')).toHaveText('$49.99');
  await expect(page.getByTestId('product').filter({ hasText: 'Cast Iron Skillet' })).toContainText('Out of stock');
});

test('searches, filters by category and sorts', async ({ page }) => {
  await page.getByTestId('search').fill('set');
  await expect(page.getByTestId('product-name')).toHaveText(['Building Blocks Set', 'Pour-Over Coffee Set']);

  await page.getByTestId('search').fill('');
  await page.getByTestId('category').selectOption('toys');
  await page.getByTestId('sort').selectOption('price-asc');
  await expect(page.getByTestId('product-name')).toHaveText(['Wooden Puzzle', 'Kite', 'Building Blocks Set']);

  await page.getByTestId('sort').selectOption('price-desc');
  await expect(page.getByTestId('product-name')).toHaveText(['Building Blocks Set', 'Kite', 'Wooden Puzzle']);

  await page.getByTestId('search').fill('laptop');
  await expect(page.getByTestId('no-products')).toHaveText('No products match');
});

test('cart counts, totals and respects stock', async ({ page }) => {
  await page.getByRole('button', { name: 'Add Clean Code to cart' }).click();
  await page.getByRole('button', { name: 'Add Clean Code to cart' }).click();
  await page.getByRole('button', { name: 'Add USB-C Hub to cart' }).click();
  await expect(page.getByTestId('cart-count')).toHaveText('3');
  await expect(page.getByTestId('cart-total')).toHaveText('$95.97');

  const blocks = page.getByRole('button', { name: 'Add Building Blocks Set to cart' });
  await blocks.click();
  await expect(blocks).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Add Cast Iron Skillet to cart' })).toBeDisabled();

  await page.getByRole('button', { name: 'Clear cart' }).click();
  await expect(page.getByTestId('cart-count')).toHaveText('0');
  await expect(page.getByTestId('cart-total')).toHaveText('$0.00');
  await expect(blocks).toBeEnabled();
});
