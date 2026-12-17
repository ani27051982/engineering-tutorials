/**
 * Unit tests for CatalogPage.
 *
 * @author Animesh Kumar Dubey
 */
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { CatalogPage } from '../../src/catalog/CatalogPage';
import type { Product } from '../../src/logic/catalog';
import { apiData } from '../helpers/mockFetch';

const products = apiData<Product[]>('products');
const names = () => screen.getAllByTestId('product-name').map((el) => el.textContent);

/**
 * React 19 only retries a component that suspended inside `act` when that
 * `act` is awaited, so pages that `use()` a promise are rendered this way.
 */
async function renderPage(loadProducts: () => Promise<Product[]>) {
  await act(async () => {
    render(<CatalogPage loadProducts={loadProducts} />);
  });
}

async function renderReady() {
  const user = userEvent.setup();
  await renderPage(() => Promise.resolve(products));
  return user;
}

describe('CatalogPage', () => {
  it('shows the Suspense fallback until the products arrive', async () => {
    let resolve!: (products: Product[]) => void;
    await renderPage(() => new Promise((r) => (resolve = r)));
    expect(screen.getByText('Loading products…')).toBeInTheDocument();
    await act(async () => resolve(products));
    expect(await screen.findAllByTestId('product')).toHaveLength(12);
    expect(screen.queryByText('Loading products…')).not.toBeInTheDocument();
  });

  it('shows the error boundary when the promise rejects', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(console, 'error').mockImplementation(() => {}); // React reports caught errors too
    await renderPage(() => Promise.reject(new Error('offline')));
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load products');
    vi.restoreAllMocks();
  });

  it('calls the loader once, not on every render', async () => {
    const load = vi.fn(() => Promise.resolve(products));
    const user = userEvent.setup();
    await renderPage(load);
    await screen.findAllByTestId('product');
    await user.type(screen.getByLabelText('Search'), 'kite');
    expect(load).toHaveBeenCalledTimes(1);
  });

  it('lists products by name with formatted prices and stock state', async () => {
    await renderReady();
    await screen.findAllByTestId('product');
    expect(names()[0]).toBe('Building Blocks Set');
    expect(screen.getAllByTestId('product-price')[0]).toHaveTextContent('$49.99');
    const skillet = screen.getByText('Cast Iron Skillet').closest('li')!;
    expect(skillet).toHaveTextContent('Out of stock');
    expect(screen.getByRole('button', { name: 'Add Cast Iron Skillet to cart' })).toBeDisabled();
  });

  it('offers every category and the three sort orders', async () => {
    await renderReady();
    await screen.findAllByTestId('product');
    const options = (id: string) =>
      Array.from(screen.getByTestId(id).querySelectorAll('option')).map((o) => [o.value, o.textContent]);
    expect(options('category')).toEqual([
      ['all', 'All categories'],
      ['books', 'books'],
      ['electronics', 'electronics'],
      ['kitchen', 'kitchen'],
      ['toys', 'toys'],
    ]);
    expect(options('sort')).toEqual([
      ['name', 'Name'],
      ['price-asc', 'Price: low to high'],
      ['price-desc', 'Price: high to low'],
    ]);
  });

  it('filters by the deferred search text and shows the empty state', async () => {
    const user = await renderReady();
    await screen.findAllByTestId('product');
    await user.type(screen.getByLabelText('Search'), 'set');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']));
    await user.clear(screen.getByLabelText('Search'));
    await user.type(screen.getByLabelText('Search'), 'laptop');
    expect(await screen.findByTestId('no-products')).toHaveTextContent('No products match');
  });

  it('applies category and sort inside a transition', async () => {
    const user = await renderReady();
    await screen.findAllByTestId('product');
    await user.selectOptions(screen.getByLabelText('Category'), 'toys');
    await user.selectOptions(screen.getByLabelText('Sort by'), 'price-desc');
    expect(screen.getByLabelText('Category')).toHaveValue('toys');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']));
  });

  it('adds to the cart until the stock runs out, then clears it', async () => {
    const user = await renderReady();
    await screen.findAllByTestId('product');
    await user.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await user.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await user.click(screen.getByRole('button', { name: 'Add USB-C Hub to cart' }));
    expect(screen.getByTestId('cart-count')).toHaveTextContent('3');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$95.97');
    const blocks = screen.getByRole('button', { name: 'Add Building Blocks Set to cart' });
    await user.click(blocks);
    expect(blocks).toBeDisabled();
    await user.click(screen.getByRole('button', { name: 'Clear cart' }));
    expect(screen.getByTestId('cart-count')).toHaveTextContent('0');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$0.00');
    expect(blocks).toBeEnabled();
  });
});
