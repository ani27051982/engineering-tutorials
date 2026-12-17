/**
 * Unit tests for catalog.component.
 *
 * @author Animesh Kumar Dubey
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Subject } from 'rxjs';

import { CartStore } from '../../src/app/catalog/cart-store.service';
import { CatalogComponent } from '../../src/app/catalog/catalog.component';
import { ProductService } from '../../src/app/catalog/product.service';
import { Product } from '../../src/app/core/logic/catalog';
import { SharedModule } from '../../src/app/shared/shared.module';
import { PRODUCTS } from '../support/demo-data';
import { alerts, allByTestId, button, byLabel, byTestId, choose, textOf, textsByTestId } from '../support/dom';

describe('CatalogComponent', () => {
  let fixture: ComponentFixture<CatalogComponent>;
  let response: Subject<Product[]>;

  beforeEach(() => {
    response = new Subject<Product[]>();
    TestBed.configureTestingModule({
      imports: [SharedModule],
      declarations: [CatalogComponent],
      // The component only knows ProductService, so a stub stands in for HTTP.
      providers: [CartStore, { provide: ProductService, useValue: { getProducts: () => response } }],
    });
    fixture = TestBed.createComponent(CatalogComponent);
    fixture.detectChanges();
  });

  function load(products = PRODUCTS): void {
    response.next(products);
    response.complete();
    fixture.detectChanges();
  }

  it('shows a loading message, then the products', () => {
    expect(textOf(fixture.nativeElement)).toContain('Loading products…');
    load();
    expect(textOf(fixture.nativeElement)).not.toContain('Loading products…');
    expect(allByTestId(fixture, 'product')).toHaveLength(12);
  });

  it('shows an alert when loading fails', () => {
    response.error(new Error('offline'));
    fixture.detectChanges();
    expect(alerts(fixture).map(textOf)).toEqual(['Could not load products']);
  });

  it('labels the controls and lists every category and sort option', () => {
    load();
    expect(byLabel(fixture, 'Search')).toBe(byTestId(fixture, 'search'));
    const category = byLabel<HTMLSelectElement>(fixture, 'Category');
    expect(Array.from(category.options).map((o) => [o.value, o.text])).toEqual([
      ['all', 'All categories'],
      ['books', 'books'],
      ['electronics', 'electronics'],
      ['kitchen', 'kitchen'],
      ['toys', 'toys'],
    ]);
    const sort = byLabel<HTMLSelectElement>(fixture, 'Sort by');
    expect(Array.from(sort.options).map((o) => [o.value, o.text])).toEqual([
      ['name', 'Name'],
      ['price-asc', 'Price: low to high'],
      ['price-desc', 'Price: high to low'],
    ]);
  });

  it('filters by category', () => {
    load();
    choose(byTestId(fixture, 'category') as HTMLSelectElement, 'books');
    fixture.detectChanges();
    expect(textsByTestId(fixture, 'product-name')).toEqual([
      'Clean Code',
      'Designing Data-Intensive Applications',
      'The Pragmatic Programmer',
    ]);
  });

  it('shows the empty message when nothing matches', () => {
    load([]);
    expect(textOf(byTestId(fixture, 'no-products'))).toBe('No products match');
  });

  it('disables "Add to cart" for out-of-stock products and once the stock is in the cart', () => {
    load();
    expect(button(fixture, 'Add Cast Iron Skillet to cart').disabled).toBe(true);
    const blocks = button(fixture, 'Add Building Blocks Set to cart');
    blocks.click();
    fixture.detectChanges();
    expect(blocks.disabled).toBe(true);
    expect(textOf(byTestId(fixture, 'cart-count'))).toBe('1');
    expect(textOf(byTestId(fixture, 'cart-total'))).toBe('$49.99');
  });
});
