/**
 * Reference data of the store: products and their current prices,
 * warehouses, the regions we ship to (tax rate, nearest warehouses), and
 * the shipping options.
 *
 * Prices are integers in cents everywhere. A price change bumps the
 * product's `priceVersion`, so a cart line can tell that the price it
 * showed is stale. The catalog is read-mostly and cached in every
 * instance, so reading it is not a store operation here.
 *
 * Tax rates are illustrative state base rates in units of 1/100,000
 * (8,875 = 8.875%): real sales tax depends on the city, the product
 * category and the date, which is why shops call a tax service.
 * @module catalog
 *
 * Author: Animesh Kumar Dubey
 */

/** Products: sku, name, price in cents, and an optional per-user purchase limit. */
export const PRODUCTS = [
  { sku: 'sku-tee', name: 'T-shirt', priceCents: 1999 },
  { sku: 'sku-socks', name: 'Socks (pair)', priceCents: 800 },
  { sku: 'sku-mug', name: 'Mug', priceCents: 1250 },
  { sku: 'sku-cap', name: 'Cap', priceCents: 2200 },
  { sku: 'sku-bottle', name: 'Bottle', priceCents: 1800 },
  { sku: 'sku-hoodie', name: 'Hoodie', priceCents: 4999 },
  { sku: 'sku-lamp', name: 'Desk lamp', priceCents: 6500 },
  { sku: 'sku-sneaker', name: 'Sneaker', priceCents: 8900 },
  { sku: 'sku-flash', name: 'Limited sneaker (flash sale)', priceCents: 12900, limitPerUser: 1 },
];

export const WAREHOUSES = ['w-east', 'w-central', 'w-west'];

/**
 * Regions we ship to: sales tax on items (per 100,000), whether shipping
 * is taxed, and the warehouses from nearest to farthest.
 */
export const REGIONS = {
  NY: { taxRate: 8875, taxShipping: true, near: ['w-east', 'w-central', 'w-west'] },
  TX: { taxRate: 6250, taxShipping: true, near: ['w-central', 'w-east', 'w-west'] },
  CA: { taxRate: 7250, taxShipping: false, near: ['w-west', 'w-central', 'w-east'] },
  OR: { taxRate: 0, taxShipping: false, near: ['w-west', 'w-central', 'w-east'] },
};

/** Shipping options: price per shipment and days to deliver by warehouse distance rank (0 = nearest). */
export const SHIPPING = {
  standard: { label: 'Standard', perShipmentCents: 599, days: (rank) => 3 + rank },
  express: { label: 'Express', perShipmentCents: 1499, days: (rank) => 1 + rank },
};

/** The product catalog with versioned prices. */
export class Catalog {
  /** @param {typeof PRODUCTS} [products] */
  constructor(products = PRODUCTS) {
    this.items = new Map(products.map((p) => [p.sku, { ...p, priceVersion: 1 }]));
    this.changes = 0;
  }

  /** @param {string} sku @returns {{sku: string, name: string, priceCents: number, priceVersion: number, limitPerUser?: number}|undefined} */
  get(sku) {
    return this.items.get(sku);
  }

  /** @param {string} sku @returns {boolean} */
  has(sku) {
    return this.items.has(sku);
  }

  /**
   * Changes a price (an admin, a repricing job, the start of a sale).
   * @param {string} sku @param {number} cents
   */
  setPrice(sku, cents) {
    const p = this.items.get(sku);
    if (!p) throw new RangeError(`unknown sku ${sku}`);
    if (!Number.isSafeInteger(cents) || cents <= 0) throw new RangeError('price must be a positive number of cents');
    if (p.priceCents === cents) return p;
    p.priceCents = cents;
    p.priceVersion++;
    this.changes++;
    return p;
  }

  /** @returns {string[]} */
  skus() {
    return [...this.items.keys()];
  }
}

/**
 * Validates a shipping address (only what the lesson needs: a known
 * region and a 5-digit ZIP code).
 * @param {any} a
 * @returns {string|null} the problem, or null
 */
export function addressProblem(a) {
  if (!a || typeof a !== 'object') return 'address required';
  // Own keys only: "constructor" or "__proto__" is on every object, but it is not a region.
  if (typeof a.region !== 'string' || !Object.hasOwn(REGIONS, a.region)) return `we do not ship to region ${JSON.stringify(a.region)} (try ${Object.keys(REGIONS).join(', ')})`;
  if (typeof a.zip !== 'string' || !/^[0-9]{5}$/.test(a.zip)) return 'zip must be 5 digits';
  return null;
}

/**
 * Shipping cost and delivery estimate for a set of shipments.
 * @param {{wh: string}[]} shipments
 * @param {string} region
 * @param {'standard'|'express'} option
 * @returns {{option: string, cents: number, etaDays: number, perShipment: {wh: string, cents: number, etaDays: number}[]}}
 */
export function shippingQuote(shipments, region, option) {
  const o = SHIPPING[option];
  if (!o) throw new RangeError(`unknown shipping option ${option}`);
  const near = REGIONS[region].near;
  const perShipment = shipments.map((s) => ({ wh: s.wh, cents: o.perShipmentCents, etaDays: o.days(near.indexOf(s.wh)) }));
  return {
    option,
    cents: perShipment.reduce((t, s) => t + s.cents, 0),
    etaDays: perShipment.reduce((t, s) => Math.max(t, s.etaDays), 0),
    perShipment,
  };
}
