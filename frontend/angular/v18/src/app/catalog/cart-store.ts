/**
 * Root cart store that holds cart state in a signal and exposes item count,
 * stock checks and totals from the shared logic.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, computed, signal } from '@angular/core';

import { CartState, addToCart, canAdd, cartCount, cartTotalCents, clearCart, initialCart, removeFromCart } from '../core/logic/cart';
import { Product } from '../core/logic/catalog';

/**
 * The cart, held in a signal. The rules (stock limits, totals) live in the
 * pure functions of core/logic/cart; the store only keeps the current state.
 * Methods that need prices take the product list, because the cart itself
 * stores only ids and quantities.
 */
@Injectable({ providedIn: 'root' })
export class CartStore {
  private readonly cart = signal<CartState>(initialCart());

  /** The cart lines, in the order products were first added. */
  readonly lines = computed(() => this.cart().lines);
  /** How many items are in the cart. */
  readonly count = computed(() => cartCount(this.cart()));

  /** Adds one of a product. Throws (via the logic) if there is no stock left. */
  add(products: Product[], productId: number): void {
    this.cart.update((c) => addToCart(c, products, productId));
  }

  /** Takes one of a product out of the cart. */
  remove(productId: number): void {
    this.cart.update((c) => removeFromCart(c, productId));
  }

  /** Empties the cart. */
  clear(): void {
    this.cart.set(clearCart());
  }

  /** Whether one more of this product fits within its stock. Reads the signal, so it is reactive in templates. */
  canAdd(products: Product[], productId: number): boolean {
    return canAdd(this.cart(), products, productId);
  }

  /** Total price in cents. */
  totalCents(products: Product[]): number {
    return cartTotalCents(this.cart(), products);
  }
}
