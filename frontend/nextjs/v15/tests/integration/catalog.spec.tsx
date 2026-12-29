/**
 * The catalogue route as Next.js assembles it: app/catalog/layout.tsx around
 * the async Server Component page, which reads data/products.json from disk.
 * The test awaits the Server Component (it is an async function), renders
 * its output and drives the Client Component inside it.
 *
 * @author Animesh Kumar Dubey
 */
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import CatalogError from '@/app/catalog/error';
import CatalogLayout from '@/app/catalog/layout';
import CatalogPage from '@/app/catalog/page';

jest.mock('next/navigation', () => ({ useRouter: () => ({ refresh: jest.fn() }) }));

/** Next.js 15 hands the page its searchParams as a Promise. */
async function renderCatalog(searchParams: Record<string, string> = {}) {
  render(<CatalogLayout>{await CatalogPage({ searchParams: Promise.resolve(searchParams) })}</CatalogLayout>);
}

const names = () => screen.queryAllByTestId('product-name').map((el) => el.textContent);

describe('catalog route', () => {
  afterEach(() => {
    delete process.env.TUTORIAL_DATA_DIR;
  });

  it('lists the server data sorted by name with formatted prices', async () => {
    await renderCatalog();
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Catalog');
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

  it('a shared link (?search=set&sort=bogus) renders already filtered, ignoring the bad sort', async () => {
    await renderCatalog({ search: 'set', sort: 'bogus' });
    expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']);
    expect(screen.getByTestId('search')).toHaveValue('set');
    expect(screen.getByTestId('sort')).toHaveValue('name');
  });

  it('a new URL on the same page replaces the query, like the Catalog link on /catalog?search=set', async () => {
    // The router keeps a page mounted when only its search params change, so
    // the new props arrive in a component that already has state.
    const page = async (searchParams: Record<string, string>) => (
      <CatalogLayout>{await CatalogPage({ searchParams: Promise.resolve(searchParams) })}</CatalogLayout>
    );
    const { rerender } = render(await page({ search: 'set' }));
    expect(names()).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']);
    await userEvent.click(screen.getByRole('button', { name: 'Add Building Blocks Set to cart' }));

    rerender(await page({}));
    expect(screen.getByTestId('search')).toHaveValue('');
    expect(screen.getAllByTestId('product')).toHaveLength(12);
    expect(screen.getByTestId('cart-count')).toHaveTextContent('0');
  });

  it('a failing data source throws, and error.tsx shows the alert under the heading', async () => {
    process.env.TUTORIAL_DATA_DIR = '/nonexistent/tutorial-data';
    const failure = await CatalogPage({ searchParams: Promise.resolve({}) }).catch((e: Error) => e);
    // fs errors come from Node's realm, not jsdom's, so check the shape rather than instanceof.
    expect(failure).toMatchObject({ code: 'ENOENT' });
    render(
      <CatalogLayout>
        <CatalogError error={failure as Error} reset={jest.fn()} />
      </CatalogLayout>,
    );
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Catalog');
    expect(screen.getByRole('alert')).toHaveTextContent('Could not load products');
  });
});
