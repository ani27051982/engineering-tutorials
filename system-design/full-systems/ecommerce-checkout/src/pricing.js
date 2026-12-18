/**
 * Prices one checkout: shipping for the planned shipments, the best
 * combination of promotions, tax per line, the total, and the share of
 * the total each shipment will capture when it ships.
 * @module pricing
 *
 * Author: Animesh Kumar Dubey
 */

import { shippingQuote } from './catalog.js';
import { bestCombination, candidates, PROMOS } from './promotions.js';
import { allocate, computeTax } from './tax.js';

/**
 * @param {object} o
 * @param {{sku: string, qty: number, unitCents: number}[]} o.lines
 * @param {string} o.region
 * @param {{wh: string, lines: {sku: string, qty: number}[]}[]} o.shipments
 * @param {'standard'|'express'} o.shippingOption
 * @param {string[]} [o.codes] codes the shopper entered
 * @param {Record<string, object>} [o.promos]
 */
export function priceOrder({ lines, region, shipments, shippingOption, codes = [], promos = PROMOS }) {
  const ship = shippingQuote(shipments, region, shippingOption);
  const best = bestCombination(candidates(codes, promos), { lines, shippingCents: ship.cents, shippingOption }, promos);
  const gross = lines.map((l) => l.qty * l.unitCents);
  const afterItem = gross.map((g, i) => g - best.lineDiscounts[i]);
  const shippingCents = ship.cents - best.shippingDiscountCents;
  const tax = computeTax({ lines: lines.map((l, i) => ({ sku: l.sku, cents: afterItem[i] })), orderDiscountCents: best.orderDiscountCents, shippingCents, region });
  const subtotalCents = gross.reduce((t, x) => t + x, 0);
  const totalCents = subtotalCents - best.itemDiscountCents - best.orderDiscountCents + shippingCents + tax.taxCents;
  // Each shipment captures a share of the total in proportion to the
  // goods it carries plus its own shipping; the shares add up exactly.
  const unit = new Map(lines.map((l) => [l.sku, l.unitCents]));
  const weights = shipments.map((s, i) => s.lines.reduce((t, l) => t + l.qty * unit.get(l.sku), 0) + ship.perShipment[i].cents);
  const amounts = allocate(totalCents, weights);
  return {
    subtotalCents, itemDiscountCents: best.itemDiscountCents, orderDiscountCents: best.orderDiscountCents,
    shippingCents, shippingDiscountCents: best.shippingDiscountCents, taxCents: tax.taxCents, totalCents,
    promoCodes: best.codes, promosConsidered: best.considered, etaDays: ship.etaDays, shippingOption,
    shipments: shipments.map((s, i) => ({ wh: s.wh, lines: s.lines, amountCents: amounts[i], etaDays: ship.perShipment[i].etaDays })),
    lines: lines.map((l, i) => ({ sku: l.sku, qty: l.qty, unitCents: l.unitCents, itemDiscountCents: best.lineDiscounts[i], orderDiscountCents: tax.lines[i].discountCents, taxCents: tax.lines[i].taxCents })),
  };
}
