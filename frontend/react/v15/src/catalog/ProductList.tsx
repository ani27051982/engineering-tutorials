/**
 * PureComponent list of filtered products with prices, stock notes and add-to-
 * cart buttons, plus a PropTypes product shape.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { PureComponent } from 'react';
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

/** PropTypes shape of one product, checked at runtime in development. */
export const productShape = PropTypes.shape({
  id: PropTypes.number.isRequired,
  name: PropTypes.string.isRequired,
  priceCents: PropTypes.number.isRequired,
  stock: PropTypes.number.isRequired,
});

/**
 * The filtered products.
 *
 * `PureComponent` (React 15.3) implements `shouldComponentUpdate` with a
 * shallow comparison of props and state, so the list skips rendering when
 * it gets the same objects as last time. That only works because the
 * parent never mutates arrays, passes a stable `onAdd` and hands over the
 * same filtered array until the query changes.
 */
export class ProductList extends PureComponent<ProductListProps, {}> {
  static propTypes = {
    products: PropTypes.arrayOf(productShape).isRequired,
    cart: PropTypes.object.isRequired,
    allProducts: PropTypes.arrayOf(productShape).isRequired,
    onAdd: PropTypes.func.isRequired,
  };

  render() {
    const { products, cart, allProducts, onAdd } = this.props;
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
  }
}
