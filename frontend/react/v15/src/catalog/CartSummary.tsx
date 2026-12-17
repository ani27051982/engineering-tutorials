/**
 * Class component showing the cart's item count and total with a Clear cart
 * button, with PropTypes checks.
 *
 * @author Animesh Kumar Dubey
 */
import PropTypes from 'prop-types';
import React, { Component } from 'react';
import { cartCount, cartTotalCents, type CartState } from '../logic/cart';
import type { Product } from '../logic/catalog';
import { formatCents } from '../logic/money';

/** Props for {@link CartSummary}. */
export interface CartSummaryProps {
  cart: CartState;
  products: Product[];
  onClear: () => void;
}

/** The cart's item count and total, plus a button to empty it. */
export class CartSummary extends Component<CartSummaryProps, {}> {
  static propTypes = {
    cart: PropTypes.object.isRequired,
    products: PropTypes.array.isRequired,
    onClear: PropTypes.func.isRequired,
  };

  render() {
    const { cart, products, onClear } = this.props;
    return (
      <section aria-label="Cart">
        <h2>Cart</h2>
        <p>
          Items: <span data-testid="cart-count">{cartCount(cart)}</span> · Total:{' '}
          <span data-testid="cart-total">{formatCents(cartTotalCents(cart, products))}</span>
        </p>
        <button type="button" onClick={onClear}>
          Clear cart
        </button>
      </section>
    );
  }
}
