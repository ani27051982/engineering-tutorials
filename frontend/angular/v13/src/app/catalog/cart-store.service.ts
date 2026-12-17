/**
 * Cart store service, provided by the catalog module, that keeps cart state in
 * a BehaviorSubject and applies the shared add and clear rules.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';

import { addToCart, CartState, clearCart, initialCart } from '../core/logic/cart';
import { Product } from '../core/logic/catalog';

/**
 * The shopping cart. Provided by CatalogModule (not 'root'), so it is
 * created with the lazy module and the cart survives moving between lessons.
 */
@Injectable()
export class CartStore {
  private readonly cart = new BehaviorSubject<CartState>(initialCart());
  /** The current cart, then every change. */
  readonly cart$ = this.cart.asObservable();

  /** Adds one of a product. Throws 'Not enough stock' past the stock level. */
  add(products: Product[], productId: number): void {
    this.cart.next(addToCart(this.cart.value, products, productId));
  }

  /** Empties the cart. */
  clear(): void {
    this.cart.next(clearCart());
  }
}
