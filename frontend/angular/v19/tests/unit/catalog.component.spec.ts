/**
 * Unit tests for catalog.component.
 *
 * @author Animesh Kumar Dubey
 */
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { CatalogComponent } from '../../src/app/catalog/catalog.component';
import { PRODUCTS_URL } from '../../src/app/catalog/product.service';
import { button, byLabel, byTestId, choose, demoProducts, settle, text, textsByTestId, typeInto } from '../helpers';

describe('CatalogComponent', () => {
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  async function render(flush = true) {
    const fixture = TestBed.createComponent(CatalogComponent);
    fixture.detectChanges();
    if (flush) {
      http.expectOne(PRODUCTS_URL).flush(demoProducts());
      await settle(fixture);
    }
    return fixture;
  }

  it('shows the loading text until the products arrive', async () => {
    const fixture = await render(false);
    expect(text(fixture.nativeElement)).toContain('Loading products…');
    http.expectOne(PRODUCTS_URL).flush(demoProducts());
    await settle(fixture);
    expect(text(fixture.nativeElement)).not.toContain('Loading products…');
    expect(textsByTestId(fixture.nativeElement, 'product')).toHaveLength(12);
  });

  it('shows an alert when the request fails', async () => {
    const fixture = await render(false);
    http.expectOne(PRODUCTS_URL).flush('boom', { status: 500, statusText: 'Server Error' });
    await settle(fixture);
    expect(fixture.nativeElement.querySelector('[role="alert"]')?.textContent).toBe('Could not load products');
  });

  it('lists products by name with prices, stock and labelled controls', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    expect(textsByTestId(root, 'product-name')[0]).toBe('Building Blocks Set');
    expect(textsByTestId(root, 'product-price')[0]).toBe('$49.99');
    const skillet = Array.from(root.querySelectorAll('[data-testid="product"]')).find((li) => text(li).includes('Cast Iron Skillet'))!;
    expect(text(skillet)).toContain('Out of stock');
    expect(button(root, 'Add Cast Iron Skillet to cart').disabled).toBe(true);
    expect(byLabel(root, 'Search')).toBe(byTestId(root, 'search'));
    const category = byLabel<HTMLSelectElement>(root, 'Category');
    expect(category.options[0].value).toBe('all');
    expect(category.options[0].text).toBe('All categories');
    expect(Array.from(byLabel<HTMLSelectElement>(root, 'Sort by').options).map((o) => [o.value, o.text])).toEqual([
      ['name', 'Name'],
      ['price-asc', 'Price: low to high'],
      ['price-desc', 'Price: high to low'],
    ]);
  });

  it('filters by search, category and sort, and says when nothing matches', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    typeInto(byTestId<HTMLInputElement>(root, 'search')!, 'set');
    await settle(fixture);
    expect(textsByTestId(root, 'product-name')).toEqual(['Building Blocks Set', 'Pour-Over Coffee Set']);

    typeInto(byTestId<HTMLInputElement>(root, 'search')!, '');
    choose(byTestId<HTMLSelectElement>(root, 'category')!, 'toys');
    choose(byTestId<HTMLSelectElement>(root, 'sort')!, 'price-asc');
    await settle(fixture);
    expect(textsByTestId(root, 'product-name')).toEqual(['Wooden Puzzle', 'Kite', 'Building Blocks Set']);

    typeInto(byTestId<HTMLInputElement>(root, 'search')!, 'laptop');
    await settle(fixture);
    expect(byTestId(root, 'no-products')?.textContent).toBe('No products match');
  });

  it('copies the category input (set by router input binding) into the select', async () => {
    const fixture = await render();
    fixture.componentRef.setInput('category', 'books');
    await settle(fixture);
    expect(byTestId<HTMLSelectElement>(fixture.nativeElement, 'category')!.value).toBe('books');
    expect(textsByTestId(fixture.nativeElement, 'product-name')).toEqual([
      'Clean Code',
      'Designing Data-Intensive Applications',
      'The Pragmatic Programmer',
    ]);
  });

  it('linkedSignal: the user can override the URL category, and a new URL category resets it', async () => {
    const fixture = await render();
    const select = () => byTestId<HTMLSelectElement>(fixture.nativeElement, 'category')!;
    fixture.componentRef.setInput('category', 'books');
    await settle(fixture);
    choose(select(), 'toys');
    await settle(fixture);
    expect(fixture.componentInstance.selectedCategory()).toBe('toys');
    fixture.componentRef.setInput('category', 'kitchen');
    await settle(fixture);
    expect(select().value).toBe('kitchen');
    expect(textsByTestId(fixture.nativeElement, 'product-name')).toEqual(['Cast Iron Skillet', "Chef's Knife", 'Pour-Over Coffee Set']);
  });

  it('binds the filter controls two-way to signals', async () => {
    const fixture = await render();
    typeInto(byTestId<HTMLInputElement>(fixture.nativeElement, 'search')!, 'kite');
    await settle(fixture);
    expect(fixture.componentInstance.search()).toBe('kite');
    fixture.componentInstance.sort.set('price-desc');
    fixture.componentInstance.search.set('');
    await settle(fixture);
    expect(byTestId<HTMLSelectElement>(fixture.nativeElement, 'sort')!.value).toBe('price-desc');
    expect(textsByTestId(fixture.nativeElement, 'product-name')[0]).toBe('Noise-Cancelling Headphones');
  });

  it('adds to the cart until the stock runs out', async () => {
    const fixture = await render();
    const root: HTMLElement = fixture.nativeElement;
    button(root, 'Add Building Blocks Set to cart').click();
    await settle(fixture);
    expect(byTestId(root, 'cart-count')?.textContent).toBe('1');
    expect(byTestId(root, 'cart-total')?.textContent).toBe('$49.99');
    expect(button(root, 'Add Building Blocks Set to cart').disabled).toBe(true);
  });
});
