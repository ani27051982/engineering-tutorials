/**
 * Unit tests for CatalogPage.
 *
 * @author Animesh Kumar Dubey
 */
import React from 'react';
import { screen, waitFor } from '@testing-library/dom';
import { render } from '../helpers/render';
import userEvent from '@testing-library/user-event';
import { CatalogPage } from '../../src/catalog/CatalogPage';
import { ProductList } from '../../src/catalog/ProductList';
import type { Product } from '../../src/logic/catalog';
import { apiData } from '../helpers/mockFetch';

const products = apiData<Product[]>('products');
const names = () => screen.getAllByTestId('product-name').map((el) => el.textContent);

function renderReady() {
  const user = userEvent.setup();
  render(<CatalogPage loadProducts={() => Promise.resolve(products)} />);
  return user;
}

describe('CatalogPage', () => {
  it('shows a loading message until the products arrive', async () => {
    renderReady();
    expect(screen.getByText('Loading products…')).toBeInTheDocument();
    expect(await screen.findAllByTestId('product')).toHaveLength(12);
    expect(screen.queryByText('Loading products…')).not.toBeInTheDocument();
  });

  it('shows an alert when loading fails', async () => {
    render(<CatalogPage loadProducts={() => Promise.reject(new Error('offline'))} />);
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load products');
  });

  it('lists products by name with formatted prices and stock state', async () => {
    renderReady();
    await screen.findAllByTestId('product');
    expect(names()[0]).toBe('Building Blocks Set');
    expect(screen.getAllByTestId('product-price')[0]).toHaveTextContent('$49.99');
    const skillet = screen.getByText('Cast Iron Skillet').closest('li')!;
    expect(skillet).toHaveTextContent('Out of stock');
    expect(screen.getByRole('button', { name: 'Add Cast Iron Skillet to cart' })).toBeDisabled();
  });

  it('offers every category and the three sort orders', async () => {
    renderReady();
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

  it('filters by the search text and shows the empty state', async () => {
    const user = renderReady();
    await screen.findAllByTestId('product');
    await user.type(screen.getByLabelText('Search'), 'set');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']));
    await user.clear(screen.getByLabelText('Search'));
    await user.type(screen.getByLabelText('Search'), 'laptop');
    expect(await screen.findByTestId('no-products')).toHaveTextContent('No products match');
  });

  it('applies category and sort', async () => {
    const user = renderReady();
    await screen.findAllByTestId('product');
    await user.selectOptions(screen.getByLabelText('Category'), 'toys');
    await user.selectOptions(screen.getByLabelText('Sort by'), 'price-desc');
    expect(screen.getByLabelText('Category')).toHaveValue('toys');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']));
  });

  it('adds to the cart until the stock runs out, then clears it', async () => {
    const user = renderReady();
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

describe('CatalogPage lifecycle', () => {
  it('a parent re-render does not re-render the PureComponent list', async () => {
    const load = () => Promise.resolve(products);
    const { rerender } = render(<CatalogPage loadProducts={load} />);
    await screen.findAllByTestId('product');
    const listRender = vi.spyOn(ProductList.prototype, 'render');
    rerender(<CatalogPage loadProducts={load} />);
    expect(listRender).not.toHaveBeenCalled();
    // A new query is a new list, so the comparison lets that one through.
    await userEvent.setup().type(screen.getByLabelText('Search'), 'k');
    expect(listRender).toHaveBeenCalledTimes(1);
    listRender.mockRestore();
  });

  it('loads in componentDidMount exactly once, even when re-rendered', async () => {
    const load = vi.fn(() => Promise.resolve(products));
    const { rerender } = render(<CatalogPage loadProducts={load} />);
    rerender(<CatalogPage loadProducts={load} />);
    await screen.findAllByTestId('product');
    expect(load).toHaveBeenCalledTimes(1);
  });

  it('ignores a response that arrives after unmounting (the mounted flag)', async () => {
    let resolve!: (products: Product[]) => void;
    const errors = vi.spyOn(console, 'error').mockImplementation(() => {});
    const { unmount } = render(<CatalogPage loadProducts={() => new Promise((r) => (resolve = r))} />);
    unmount();
    resolve(products);
    await new Promise((r) => setTimeout(r, 0));
    // React 15 would print "Can only update a mounted or mounting component".
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  });
});
