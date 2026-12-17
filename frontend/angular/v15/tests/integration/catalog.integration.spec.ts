/**
 * The catalogue journey: products come through the real HttpClient and
 * interceptor, and only the network is faked (HttpTestingController).
 *
 * @author Animesh Kumar Dubey
 */
import { TUTORIAL_HEADER } from '../../src/app/core/http/api.interceptor';
import { AppHarness, startApp } from '../support/app-harness';
import { PRODUCTS } from '../support/demo-data';
import { alerts, allByTestId, button, byTestId, choose, textOf, textsByTestId, typeInto } from '../support/dom';

async function openCatalog(): Promise<AppHarness> {
  const app = await startApp('/catalog');
  const req = app.http.expectOne('/api/products.json');
  expect(req.request.method).toBe('GET');
  // The interceptor tagged the request on its way out.
  expect(req.request.headers.get(TUTORIAL_HEADER)).toMatch(/^angular-v\d+$/);
  req.flush(PRODUCTS);
  await app.settle();
  return app;
}

describe('catalog journey', () => {
  it('shows a loading message until the products arrive', async () => {
    const app = await startApp('/catalog');
    expect(app.root.textContent).toContain('Loading products…');
    app.http.expectOne('/api/products.json').flush(PRODUCTS);
    await app.settle();
    expect(app.root.textContent).not.toContain('Loading products…');
    expect(allByTestId(app.root, 'product')).toHaveLength(12);
  });

  it('shows an alert when the request fails', async () => {
    const app = await startApp('/catalog');
    app.http.expectOne('/api/products.json').flush('boom', { status: 500, statusText: 'Server Error' });
    await app.settle();
    expect(alerts(app.root).map(textOf)).toEqual(['Could not load products']);
    expect(allByTestId(app.root, 'product')).toHaveLength(0);
  });

  it('lists products sorted by name with formatted prices', async () => {
    const app = await openCatalog();
    expect(textsByTestId(app.root, 'product-name')[0]).toBe('Building Blocks Set');
    expect(textOf(byTestId(allByTestId(app.root, 'product')[0], 'product-price'))).toBe('$49.99');
    const skillet = allByTestId(app.root, 'product').find((li) => li.textContent!.includes('Cast Iron Skillet'))!;
    expect(textOf(skillet)).toContain('Out of stock');
  });

  it('searches, filters by category and sorts', async () => {
    const app = await openCatalog();
    const search = byTestId(app.root, 'search') as HTMLInputElement;
    typeInto(search, 'set');
    await app.settle();
    expect(textsByTestId(app.root, 'product-name')).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']);

    typeInto(search, '');
    choose(byTestId(app.root, 'category') as HTMLSelectElement, 'toys');
    choose(byTestId(app.root, 'sort') as HTMLSelectElement, 'price-asc');
    await app.settle();
    expect(textsByTestId(app.root, 'product-name')).toEqual(['Wooden Puzzle', 'Kite', 'Building Blocks Set']);

    choose(byTestId(app.root, 'sort') as HTMLSelectElement, 'price-desc');
    await app.settle();
    expect(textsByTestId(app.root, 'product-name')).toEqual(['Building Blocks Set', 'Kite', 'Wooden Puzzle']);

    typeInto(search, 'laptop');
    await app.settle();
    expect(textOf(byTestId(app.root, 'no-products'))).toBe('No products match');
  });

  it('cart counts, totals and respects stock', async () => {
    const app = await openCatalog();
    await app.click(button(app.root, 'Add Clean Code to cart'));
    await app.click(button(app.root, 'Add Clean Code to cart'));
    await app.click(button(app.root, 'Add USB-C Hub to cart'));
    expect(textOf(byTestId(app.root, 'cart-count'))).toBe('3');
    expect(textOf(byTestId(app.root, 'cart-total'))).toBe('$95.97');

    await app.click(button(app.root, 'Add Building Blocks Set to cart'));
    expect(button(app.root, 'Add Building Blocks Set to cart').disabled).toBe(true);
    expect(button(app.root, 'Add Cast Iron Skillet to cart').disabled).toBe(true);

    await app.click(button(app.root, 'Clear cart'));
    expect(textOf(byTestId(app.root, 'cart-count'))).toBe('0');
    expect(textOf(byTestId(app.root, 'cart-total'))).toBe('$0.00');
    expect(button(app.root, 'Add Building Blocks Set to cart').disabled).toBe(false);
  });
});
