/**
 * List of filtered products with name, price, stock note and an add-to-cart
 * button, or a no-match message.
 *
 * @author Animesh Kumar Dubey
 */
import { useHydrated } from '@/layout/useHydrated';
import type { CartState } from '@/logic/cart';
import { canAdd } from '@/logic/cart';
import type { Product } from '@/logic/catalog';
import { formatCents } from '@/logic/money';

/** Props: the products to show, the whole catalogue (for stock checks) and the cart. */
export interface ProductListProps {
  shown: Product[];
  all: Product[];
  cart: CartState;
  onAdd: (productId: number) => void;
}

/** The filtered products, each with its price and an add-to-cart button. */
export function ProductList({ shown, all, cart, onAdd }: ProductListProps) {
  const hydrated = useHydrated();
  if (shown.length === 0) return <p data-testid="no-products">No products match</p>;
  return (
    <ul className="plain">
      {shown.map((p) => (
        <li key={p.id} data-testid="product" className="row">
          <span data-testid="product-name">{p.name}</span>
          <span data-testid="product-price">{formatCents(p.priceCents)}</span>
          {p.stock === 0 && <span>Out of stock</span>}
          <button
            type="button"
            aria-label={`Add ${p.name} to cart`}
            disabled={!hydrated || !canAdd(cart, all, p.id)}
            onClick={() => onAdd(p.id)}
          >
            Add to cart
          </button>
        </li>
      ))}
    </ul>
  );
}
