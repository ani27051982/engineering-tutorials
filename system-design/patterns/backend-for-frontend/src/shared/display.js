/**
 * The shared PRESENTATION library both BFFs import (a versioned package in
 * a real company: @shop/bff-display). It holds formatting rules that must
 * read the same on every screen: money, discount percent, image sizes,
 * truncation, rating rounding, page cursors.
 *
 * What does NOT belong here: business rules (what a product costs, who may
 * review, what is in stock). Those live in the domain services, or every
 * BFF ends up with its own slightly different copy. The duplication trap
 * is shown in scripts/scenarios.js (ownership example): two copies of
 * `discountPercent` that rounded differently disagreed on real products.
 *
 * Library vs service: a library is fast (no extra call) but a rule change
 * ships only when every BFF redeploys with the new version, so for a while
 * two screens disagree; a shared service (or a field computed by pricing)
 * changes everywhere at once, at the cost of a call or a contract change.
 * @module shared/display
 *
 * @author Animesh Kumar Dubey
 */

/** Version of this library; each BFF reports the one it runs in /health. */
export const DISPLAY_LIB_VERSION = '1.5.0';

const SYMBOLS = { USD: '$', EUR: '€', GBP: '£' };

/**
 * @param {number} cents @param {string} [currency]
 * @returns {string} "$1,234.50"
 */
export function formatMoney(cents, currency = 'USD') {
  const units = Math.floor(Math.abs(cents) / 100).toLocaleString('en-US');
  const rest = String(Math.abs(cents) % 100).padStart(2, '0');
  return `${cents < 0 ? '-' : ''}${SYMBOLS[currency] ?? `${currency} `}${units}.${rest}`;
}

/**
 * The one discount rule: percent off the list price, rounded half up.
 * @param {number} listCents @param {number} amountCents
 * @returns {number} 0..100
 */
export function discountPercent(listCents, amountCents) {
  if (!(listCents > 0) || amountCents >= listCents) return 0;
  return Math.round((100 * (listCents - amountCents)) / listCents);
}

/**
 * @param {{amountCents: number, listCents: number, currency: string}} price
 * @returns {{amount: string, was: string|null, discountPct: number}}
 */
export function priceView(price) {
  const pct = discountPercent(price.listCents, price.amountCents);
  return { amount: formatMoney(price.amountCents, price.currency), was: pct > 0 ? formatMoney(price.listCents, price.currency) : null, discountPct: pct };
}

/** Resized image URL (the image CDN resizes on the fly). */
export const imageAt = (url, width) => `${url}?w=${width}`;

/**
 * Cuts at a word boundary and adds "...".
 * @param {string} text @param {number} max
 * @returns {string}
 */
export function truncate(text, max) {
  if (text.length <= max) return text;
  const cut = text.slice(0, max - 3);
  const space = cut.lastIndexOf(' ');
  return `${space > max / 2 ? cut.slice(0, space) : cut}...`;
}

/** One decimal, as every screen shows it. */
export const roundRating = (average) => Math.round(average * 10) / 10;

/**
 * Page cursor for infinite scroll (mobile). Base64url JSON, so an honest
 * client treats it as opaque and the BFF may change what is inside. It is
 * not signed: anyone can build one for another valid offset. That does no
 * harm here (every page is public); sign it (HMAC) where that matters.
 * @param {number} offset @returns {string}
 */
export function encodeCursor(offset) {
  return Buffer.from(JSON.stringify({ o: offset })).toString('base64url');
}

/**
 * @param {string|null|undefined} cursor
 * @returns {number|null} the offset, or null if the cursor is malformed or out of range
 */
export function decodeCursor(cursor) {
  if (cursor === undefined || cursor === null || cursor === '') return 0;
  if (typeof cursor !== 'string' || cursor.length > 64 || !/^[A-Za-z0-9_-]+$/.test(cursor)) return null;
  try {
    const v = JSON.parse(Buffer.from(cursor, 'base64url').toString('utf8'));
    return Number.isInteger(v?.o) && v.o >= 0 && v.o <= 1_000_000 ? v.o : null;
  } catch {
    return null;
  }
}
