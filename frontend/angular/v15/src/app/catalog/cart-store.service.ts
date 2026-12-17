import { Injectable } from '@angular/core';
import { BehaviorSubject } from 'rxjs';

import { addToCart, CartState, clearCart, initialCart } from '../core/logic/cart';
import { Product } from '../core/logic/catalog';

/**
 * The shopping cart. Provided by the lazy catalog route (`providers` in
 * catalog.routes.ts), not 'root': it is created the first time the lesson
 * is visited and then survives moving between lessons.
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
