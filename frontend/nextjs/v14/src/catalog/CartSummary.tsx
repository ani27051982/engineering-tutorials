/**
 * Cart summary showing the item count and total price with a Clear cart button
 * enabled after hydration.
 *
 * @author Animesh Kumar Dubey
 */
import { useHydrated } from '@/layout/useHydrated';
import { CartState, cartCount, cartTotalCents } from '@/logic/cart';
import type { Product } from '@/logic/catalog';
import { formatCents } from '@/logic/money';

/** Item count, total and a Clear cart button. */
export function CartSummary({ cart, products, onClear }: { cart: CartState; products: Product[]; onClear: () => void }) {
  const hydrated = useHydrated();
  return (
    <aside className="card row" aria-label="Cart">
      <span>
        Items in cart: <strong data-testid="cart-count">{cartCount(cart)}</strong>
      </span>
      <span>
        Total: <strong data-testid="cart-total">{formatCents(cartTotalCents(cart, products))}</strong>
      </span>
      <button type="button" onClick={onClear} disabled={!hydrated}>
        Clear cart
      </button>
    </aside>
  );
}
