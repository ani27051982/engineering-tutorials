/**
 * The catalogue page with its real getServerSideProps: products are read
 * from data/products.json on the "server" (the test process), passed as
 * props, and the page is rendered with them, as Next.js does per request.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { GetServerSidePropsContext } from 'next';
import CatalogPage, { CatalogPageProps, getServerSideProps } from '@/pages/catalog';

async function renderCatalog() {
  const result = await getServerSideProps({} as GetServerSidePropsContext);
  if (!('props' in result)) throw new Error('expected props');
  render(<CatalogPage {...(result.props as CatalogPageProps)} />);
}

const names = () => screen.queryAllByTestId('product-name').map((el) => el.textContent);

describe('catalog page', () => {
  afterEach(() => {
    delete process.env.TUTORIAL_DATA_DIR;
  });

  it('lists the server data sorted by name with formatted prices', async () => {
    await renderCatalog();
    expect(screen.getAllByTestId('product')).toHaveLength(12);
    expect(names()[0]).toBe('Building Blocks Set');
    expect(screen.getAllByTestId('product-price')[0]).toHaveTextContent('$49.99');
    expect(screen.getByText('Cast Iron Skillet').closest('li')).toHaveTextContent('Out of stock');
  });

  it('searches, filters by category and sorts', async () => {
    await renderCatalog();
    await userEvent.type(screen.getByTestId('search'), 'set');
    expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']);

    await userEvent.clear(screen.getByTestId('search'));
    await userEvent.selectOptions(screen.getByTestId('category'), 'toys');
    await userEvent.selectOptions(screen.getByTestId('sort'), 'price-asc');
    expect(names()).toEqual(['Wooden Puzzle', 'Kite', 'Building Blocks Set']);
    await userEvent.selectOptions(screen.getByTestId('sort'), 'price-desc');
    expect(names()).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']);

    await userEvent.type(screen.getByTestId('search'), 'laptop');
    expect(screen.getByTestId('no-products')).toHaveTextContent('No products match');
  });

  it('counts, totals and respects stock in the cart', async () => {
    await renderCatalog();
    await userEvent.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await userEvent.click(screen.getByRole('button', { name: 'Add Clean Code to cart' }));
    await userEvent.click(screen.getByRole('button', { name: 'Add USB-C Hub to cart' }));
    expect(screen.getByTestId('cart-count')).toHaveTextContent('3');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$95.97');

    const blocks = screen.getByRole('button', { name: 'Add Building Blocks Set to cart' });
    await userEvent.click(blocks);
    expect(blocks).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Add Cast Iron Skillet to cart' })).toBeDisabled();

    await userEvent.click(screen.getByRole('button', { name: 'Clear cart' }));
    expect(screen.getByTestId('cart-count')).toHaveTextContent('0');
    expect(screen.getByTestId('cart-total')).toHaveTextContent('$0.00');
    expect(blocks).toBeEnabled();
  });

  it('shows an alert when the server cannot load the products', async () => {
    process.env.TUTORIAL_DATA_DIR = '/nonexistent/tutorial-data';
    await renderCatalog();
    expect(screen.getByRole('alert')).toHaveTextContent('Could not load products');
    expect(screen.queryAllByTestId('product')).toHaveLength(0);
  });
});
