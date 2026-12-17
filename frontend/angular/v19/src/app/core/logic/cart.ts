/**
 * Shopping cart as pure functions over a list of lines.
 *
 * Generated from frontend/shared/logic: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */
import { Product } from './catalog';

export interface CartLine {
  productId: number;
  qty: number;
}

export interface CartState {
  /** In the order products were first added. */
  lines: CartLine[];
}

export function initialCart(): CartState {
  return { lines: [] };
}

function qtyOf(cart: CartState, productId: number): number {
  const line = cart.lines.find((l) => l.productId === productId);
  return line ? line.qty : 0;
}

/** True when one more of this product fits within its stock. */
export function canAdd(cart: CartState, products: Product[], productId: number): boolean {
  const product = products.find((p) => p.id === productId);
  return !!product && qtyOf(cart, productId) < product.stock;
}

export function addToCart(cart: CartState, products: Product[], productId: number): CartState {
  const product = products.find((p) => p.id === productId);
  if (!product) throw new Error('Unknown product');
  const qty = qtyOf(cart, productId) + 1;
  if (qty > product.stock) throw new Error('Not enough stock');
  if (qty === 1) return { lines: [...cart.lines, { productId, qty }] };
  return { lines: cart.lines.map((l) => (l.productId === productId ? { ...l, qty } : l)) };
}

export function removeFromCart(cart: CartState, productId: number): CartState {
  const qty = qtyOf(cart, productId);
  if (qty === 0) throw new Error('Not in cart');
  if (qty === 1) return { lines: cart.lines.filter((l) => l.productId !== productId) };
  return { lines: cart.lines.map((l) => (l.productId === productId ? { ...l, qty: qty - 1 } : l)) };
}

export function clearCart(): CartState {
  return initialCart();
}

export function cartCount(cart: CartState): number {
  return cart.lines.reduce((sum, l) => sum + l.qty, 0);
}

export function cartTotalCents(cart: CartState, products: Product[]): number {
  return cart.lines.reduce((sum, l) => {
    const product = products.find((p) => p.id === l.productId);
    return sum + (product ? product.priceCents * l.qty : 0);
  }, 0);
}
