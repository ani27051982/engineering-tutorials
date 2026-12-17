/**
 * Integration tests for catalog.
 *
 * @author Animesh Kumar Dubey
 */
import { screen, waitFor } from '@testing-library/react';
import { mockFetch } from '../helpers/mockFetch';
import { renderApp } from '../helpers/renderApp';

const names = () => screen.getAllByTestId('product-name').map((el) => el.textContent);

describe('catalog journey (real HTTP layer, fetch mocked at the edge)', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('loads /api/products.json once and lists twelve products', async () => {
    const fetchSpy = mockFetch();
    await renderApp('/catalog'); // the fallback itself is covered by the unit test
    expect(await screen.findAllByTestId('product')).toHaveLength(12);
    expect(fetchSpy).toHaveBeenCalledTimes(1);
    expect(fetchSpy.mock.calls[0][0]).toBe('/api/products.json');
  });

  it('searches, filters and sorts like the e2e journey', async () => {
    mockFetch();
    const { user } = await renderApp('/catalog');
    await screen.findAllByTestId('product');
    await user.type(screen.getByTestId('search'), 'set');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']));
    await user.clear(screen.getByTestId('search'));
    await user.selectOptions(screen.getByTestId('category'), 'toys');
    await user.selectOptions(screen.getByTestId('sort'), 'price-asc');
    await waitFor(() => expect(names()).toEqual(['Wooden Puzzle', 'Kite', 'Building Blocks Set']));
    await user.selectOptions(screen.getByTestId('sort'), 'price-desc');
    await waitFor(() => expect(names()).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']));
    await user.type(screen.getByTestId('search'), 'laptop');
    expect(await screen.findByTestId('no-products')).toHaveTextContent('No products match');
  });

  it('keeps the cart within stock', async () => {
    mockFetch();
    const { user } = await renderApp('/catalog');
    await screen.findAllByTestId('product');
    await user.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await user.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await user.click(screen.getByRole('button', { name: 'Add USB-C Hub to cart' }));
    expect(screen.getByTestId('cart-count')).toHaveTextContent('3');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$95.97');
    await user.click(screen.getByRole('button', { name: 'Add Building Blocks Set to cart' }));
    expect(screen.getByRole('button', { name: 'Add Building Blocks Set to cart' })).toBeDisabled();
  });

  it('shows the error alert when the server fails', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(console, 'error').mockImplementation(() => {}); // the boundary and React both log the error
    mockFetch({ failing: ['/api/products.json'] });
    await renderApp('/catalog');
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load products');
    vi.restoreAllMocks();
  });
});
