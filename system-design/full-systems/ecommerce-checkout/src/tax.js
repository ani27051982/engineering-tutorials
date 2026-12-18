/**
 * Money arithmetic for the checkout: splitting an order-level discount
 * across lines without losing a cent, and sales tax per line.
 *
 * Why per line: an order-level discount (10% off, $15 off) lowers the
 * taxable amount of every line, and refunds, partial shipments and tax
 * reports all work per line. So the discount is allocated to the lines in
 * proportion to their value (largest remainder method: the allocated
 * cents always add up to the discount), then each line's tax is rounded
 * half up. Rounding the order total once instead gives a different tax,
 * and flooring each line's share loses cents (the naive allocation,
 * kept for the regression test).
 * @module tax
 *
 * Author: Animesh Kumar Dubey
 */

import { REGIONS } from './catalog.js';

/** Tax rates are integers per 100,000. */
export const RATE_SCALE = 100_000;

/**
 * Splits `total` cents in proportion to `weights` so that the parts add
 * up to `total` exactly (largest remainder; ties go to the earlier part).
 * @param {number} total integer cents
 * @param {number[]} weights non-negative
 * @returns {number[]}
 */
export function allocate(total, weights) {
  const sum = weights.reduce((t, w) => t + w, 0);
  if (weights.length === 0) return [];
  if (sum === 0) return weights.map((_, i) => (i === 0 ? total : 0));
  const exact = weights.map((w) => (total * w) / sum);
  const parts = exact.map((x) => Math.floor(x));
  let left = total - parts.reduce((t, x) => t + x, 0);
  const order = exact.map((x, i) => ({ i, r: x - Math.floor(x) })).sort((a, b) => b.r - a.r || a.i - b.i);
  for (let k = 0; left > 0; k = (k + 1) % order.length, left--) parts[order[k].i]++;
  return parts;
}

/** The bug: floor every share. The parts add up to less than `total`. */
export function allocateFloor(total, weights) {
  const sum = weights.reduce((t, w) => t + w, 0);
  return weights.map((w) => (sum ? Math.floor((total * w) / sum) : 0));
}

/** Tax on `cents` at `rate` per 100,000, rounded half up, in integers. */
export function taxOf(cents, rate) {
  return Math.floor((cents * rate + RATE_SCALE / 2) / RATE_SCALE);
}

/**
 * Sales tax for an order.
 * @param {object} o
 * @param {{sku: string, cents: number}[]} o.lines line value after item-level discounts
 * @param {number} o.orderDiscountCents order-level discount to spread over the lines
 * @param {number} o.shippingCents shipping charged (after a free-shipping promo)
 * @param {string} o.region
 * @param {boolean} [o.floorAllocation] use the cent-losing allocation (bug)
 * @returns {{lines: {sku: string, discountCents: number, netCents: number, taxCents: number}[], itemsTaxCents: number, shippingTaxCents: number, taxCents: number, discountAllocatedCents: number}}
 */
export function computeTax({ lines, orderDiscountCents, shippingCents, region, floorAllocation = false }) {
  const r = REGIONS[region];
  if (!r) throw new RangeError(`unknown region ${region}`);
  const shares = (floorAllocation ? allocateFloor : allocate)(orderDiscountCents, lines.map((l) => l.cents));
  const out = lines.map((l, i) => {
    const net = l.cents - shares[i];
    return { sku: l.sku, discountCents: shares[i], netCents: net, taxCents: taxOf(net, r.taxRate) };
  });
  const itemsTaxCents = out.reduce((t, l) => t + l.taxCents, 0);
  const shippingTaxCents = r.taxShipping ? taxOf(shippingCents, r.taxRate) : 0;
  return {
    lines: out, itemsTaxCents, shippingTaxCents, taxCents: itemsTaxCents + shippingTaxCents,
    discountAllocatedCents: shares.reduce((t, x) => t + x, 0),
  };
}
