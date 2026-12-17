/**
 * Memoised list of filtered products with prices, stock notes and add-to-cart
 * buttons, skipping renders while the deferred query lags.
 *
 * @author Animesh Kumar Dubey
 */
import { memo } from 'react';
import { canAdd, type CartState } from '../logic/cart';
import type { Product } from '../logic/catalog';
import { formatCents } from '../logic/money';

/** Props for {@link ProductList}. */
export interface ProductListProps {
  products: Product[];
  cart: CartState;
  allProducts: Product[];
  onAdd: (productId: number) => void;
}

/**
 * The filtered products. Wrapped in `memo` so that typing in the search box
 * (an urgent update) does not re-render the list until the *deferred* query
 * catches up: with useDeferredValue the list's props stay the same during
 * the urgent render, and memo skips it.
 */
export const ProductList = memo(function ProductList({ products, cart, allProducts, onAdd }: ProductListProps) {
  if (products.length === 0) return <p data-testid="no-products">No products match</p>;
  return (
    <ul className="products">
      {products.map((p) => (
        <li key={p.id} data-testid="product">
          <span data-testid="product-name">{p.name}</span>
          <span data-testid="product-price">{formatCents(p.priceCents)}</span>
          {p.stock === 0 && <span className="muted">Out of stock</span>}
          <button type="button" disabled={!canAdd(cart, allProducts, p.id)} onClick={() => onAdd(p.id)}>
            Add {p.name} to cart
          </button>
        </li>
      ))}
    </ul>
  );
});
