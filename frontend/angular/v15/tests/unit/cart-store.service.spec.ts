/**
 * Unit tests for cart-store.service.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { CartStore } from '../../src/app/catalog/cart-store.service';
import { CATALOG_ROUTES } from '../../src/app/catalog/catalog.routes';
import { CartState } from '../../src/app/core/logic/cart';
import { PRODUCTS } from '../support/demo-data';

describe('CartStore', () => {
  let store: CartStore;
  let cart: CartState;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [CartStore] });
    store = TestBed.inject(CartStore);
    store.cart$.subscribe((c) => (cart = c));
  });

  it('is provided by the catalog route, not the root injector', () => {
    expect(CATALOG_ROUTES[0].providers).toContain(CartStore);
  });

  it('adds products and counts quantities per line', () => {
    store.add(PRODUCTS, 1);
    store.add(PRODUCTS, 1);
    store.add(PRODUCTS, 6);
    expect(cart.lines).toEqual([
      { productId: 1, qty: 2 },
      { productId: 6, qty: 1 },
    ]);
  });

  it('refuses to add past the stock and clears', () => {
    const outOfStock = PRODUCTS.find((p) => p.stock === 0)!;
    expect(() => store.add(PRODUCTS, outOfStock.id)).toThrow('Not enough stock');
    store.add(PRODUCTS, 1);
    store.clear();
    expect(cart.lines).toEqual([]);
  });
});
