/**
 * Memoised list of filtered products with prices, stock notes and add-to-cart
 * buttons.
 *
 * @author Animesh Kumar Dubey
 */
import React, { memo } from 'react';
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
 * The filtered products. `memo` skips re-rendering when the props are the
 * same objects as last time (for example when only the cart summary's
 * parent re-rendered for an unrelated reason).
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
