/**
 * The public API that both the monolith and the new services serve, and
 * that the facade routes. Route names are a fixed list, so they are safe
 * as metric labels (never an order or customer id).
 *
 * A route group ('orders', 'customers') is the unit of migration: the
 * routes of one group share their canary salt, so a user has the same
 * bucket on all of them, and routes with the same rule send that user to
 * the same side.
 * @module routes
 *
 * @author Animesh Kumar Dubey
 */

import { HttpError } from './errors.js';

export const ROUTES = Object.freeze([
  { name: 'orders_get', method: 'GET', pattern: /^\/orders\/(o-\d{7})$/, group: 'orders', write: false },
  { name: 'orders_create', method: 'POST', pattern: /^\/orders$/, group: 'orders', write: true },
  { name: 'orders_cancel', method: 'POST', pattern: /^\/orders\/(o-\d{7})\/cancel$/, group: 'orders', write: true },
  { name: 'customers_get', method: 'GET', pattern: /^\/customers\/(c-\d{5})$/, group: 'customers', write: false },
  { name: 'customers_update', method: 'PUT', pattern: /^\/customers\/(c-\d{5})$/, group: 'customers', write: true },
]);

export const ROUTE_NAMES = Object.freeze(ROUTES.map((r) => r.name));
export const GROUPS = Object.freeze(['orders', 'customers']);
export const routeByName = (name) => ROUTES.find((r) => r.name === name);

/**
 * @param {string} method @param {string} path (no query string)
 * @returns {{route: object, id: string|undefined}|{route: null, status: 404|405}}
 */
export function matchRoute(method, path) {
  let pathMatched = false;
  for (const route of ROUTES) {
    const m = route.pattern.exec(path);
    if (!m) continue;
    if (route.method === method) return { route, id: m[1] };
    pathMatched = true;
  }
  return { route: null, status: pathMatched ? 405 : 404 };
}

export const CURRENCIES = Object.freeze(['USD', 'EUR']);
const SKU = /^SKU-\d{1,6}$/;

/**
 * Validates the body of POST /orders (the same contract on both sides).
 * @returns {{customerId: string, currency: string, lines: {sku: string, qty: number, priceCents: number}[]}}
 */
export function parseCreateOrder(body) {
  if (body === null || typeof body !== 'object') throw new HttpError(400, 'body must be a JSON object');
  const { customerId, currency, lines } = body;
  if (typeof customerId !== 'string' || !/^c-\d{5}$/.test(customerId)) throw new HttpError(400, '"customerId" must look like c-00042');
  if (!CURRENCIES.includes(currency)) throw new HttpError(400, `"currency" must be one of ${CURRENCIES.join(', ')}`);
  if (!Array.isArray(lines) || lines.length < 1 || lines.length > 20) throw new HttpError(400, '"lines" must have 1 to 20 items');
  return {
    customerId,
    currency,
    lines: lines.map((l) => {
      if (!l || typeof l.sku !== 'string' || !SKU.test(l.sku) || !Number.isInteger(l.qty) || l.qty < 1 || l.qty > 99 || !Number.isInteger(l.priceCents) || l.priceCents < 1 || l.priceCents > 10_000_000) {
        throw new HttpError(400, 'each line needs sku (SKU-123), qty 1..99 and integer priceCents 1..10000000');
      }
      return { sku: l.sku, qty: l.qty, priceCents: l.priceCents };
    }),
  };
}

/** Validates the body of PUT /customers/:id: any of email, firstName, lastName. */
export function parseCustomerPatch(body) {
  if (body === null || typeof body !== 'object') throw new HttpError(400, 'body must be a JSON object');
  const out = {};
  if (body.email !== undefined) {
    if (typeof body.email !== 'string' || !/^[a-z0-9._+-]{1,64}@[a-z0-9.-]{1,64}$/.test(body.email)) throw new HttpError(400, '"email" must be a lower-case address');
    out.email = body.email;
  }
  for (const f of ['firstName', 'lastName']) {
    if (body[f] === undefined) continue;
    // Trimmed here because the ACL trims names: both stores must hold the same text.
    const name = typeof body[f] === 'string' ? body[f].trim() : '';
    if (name.length < 1 || name.length > 40) throw new HttpError(400, `"${f}" must be 1 to 40 characters`);
    out[f] = name;
  }
  if (Object.keys(out).length === 0) throw new HttpError(400, 'nothing to update');
  return out;
}

/** Sum of qty x price. */
export const totalOf = (lines) => lines.reduce((t, l) => t + l.qty * l.priceCents, 0);
