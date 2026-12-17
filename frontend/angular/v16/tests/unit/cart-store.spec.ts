/**
 * Unit tests for cart-store.
 *
 * @author Animesh Kumar Dubey
 */
import { TestBed } from '@angular/core/testing';

import { CartStore } from '../../src/app/catalog/cart-store';
import { demoProducts } from '../helpers';

describe('CartStore (signals)', () => {
  const products = demoProducts();
  let cart: CartStore;

  beforeEach(() => {
    cart = TestBed.inject(CartStore);
  });

  it('counts and totals what was added', () => {
    cart.add(products, 1);
    cart.add(products, 1);
    cart.add(products, 6);
    expect(cart.count()).toBe(3);
    expect(cart.totalCents(products)).toBe(3299 * 2 + 2999);
    expect(cart.lines()).toEqual([
      { productId: 1, qty: 2 },
      { productId: 6, qty: 1 },
    ]);
  });

  it('respects stock: canAdd turns false and add throws', () => {
    expect(cart.canAdd(products, 11)).toBe(true);
    cart.add(products, 11);
    expect(cart.canAdd(products, 11)).toBe(false);
    expect(() => cart.add(products, 11)).toThrow('Not enough stock');
    expect(cart.canAdd(products, 8)).toBe(false);
  });

  it('removes one at a time and clears', () => {
    cart.add(products, 1);
    cart.add(products, 1);
    cart.remove(1);
    expect(cart.count()).toBe(1);
    cart.clear();
    expect(cart.count()).toBe(0);
    expect(cart.totalCents(products)).toBe(0);
  });
});
