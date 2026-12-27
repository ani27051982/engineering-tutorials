/**
 * The legacy monolith: its tables (ORD_HDR, CUST_MST in a ChangeLogStore),
 * its seed data, and the orders and customers modules of its HTTP API,
 * which is the public API the facade must keep serving unchanged while the
 * modules move out.
 *
 * Its public answers carry two fields that differ on every call
 * (`generatedAt`, `servedBy`), list order lines in the order they were
 * entered, and print timestamps with milliseconds. None of that is a
 * difference a client cares about, and all of it would make a naive
 * shadow comparison report 100% mismatches (see diff.js).
 * @module legacy
 *
 * @author Animesh Kumar Dubey
 */

import { formatLegacyTs, parseLegacyTs, parseLines, parseMoney } from './acl.js';
import { HttpError, response } from './errors.js';
import { IdempotencyKeys } from './idempotency.js';
import { mulberry32 } from './clock.js';
import { matchRoute, parseCreateOrder, parseCustomerPatch, totalOf } from './routes.js';

/** Tenants of the shop: code, currency, share of customers. */
export const TENANTS = Object.freeze([
  { code: 'ACME', currency: 'USD', weight: 30 },
  { code: 'INITECH', currency: 'USD', weight: 18 },
  { code: 'GLOBEX', currency: 'EUR', weight: 14 },
  { code: 'UMBRELLA', currency: 'USD', weight: 12 },
  { code: 'HOOLI', currency: 'EUR', weight: 9 },
  { code: 'STARK', currency: 'USD', weight: 8 },
  { code: 'WAYNE', currency: 'USD', weight: 6 },
  { code: 'TYRELL', currency: 'EUR', weight: 3 },
]);

/** Legacy order numbers stop here; the new orders service allocates from NEW_ORDER_START. */
export const LEGACY_ORDER_MAX = 4_999_999;
export const NEW_ORDER_START = 5_000_000;

const FIRST = ['Ana', 'Ben', 'Chen', 'Dana', 'Eli', 'Fatima', 'Gus', 'Hana', 'Ivan', 'Jun', 'Kofi', 'Lea', 'Mia', 'Nils', 'Omar', 'Priya'];
const LAST = ['Smith', 'Garcia', 'Kim', 'Novak', 'Okafor', 'Rossi', 'Sato', 'Schmidt', 'Silva', 'Tan', 'Weber', 'Yilmaz'];

/** A price like 19.99 drawn from a few realistic shapes. */
function priceOf(rand) {
  const base = 1 + Math.floor(rand() * 200);
  const cents = [99, 95, 49, 0, 50, 29, 19, 9][Math.floor(rand() * 8)];
  return base * 100 + cents;
}

/** Legacy local timestamp for a time in the seed period (Nov and Dec 2026). */
const seedTs = (rand) => formatLegacyTs(new Date(Date.UTC(2026, 10, 1) + Math.floor(rand() * 45 * 86_400) * 1000).toISOString());

/**
 * Fills a legacy store with customers and orders. Customers are spread over
 * tenants by weight; orders go to customers by a skewed draw, so a few big
 * customers own many orders (the hot keys of the CDC section).
 * @param {import('./store.js').ChangeLogStore} store
 * @param {{customers?: number, orders?: number, seed?: number}} [o]
 */
export function seedLegacy(store, { customers = 400, orders = 2000, seed = 7 } = {}) {
  const rand = mulberry32(seed);
  const total = TENANTS.reduce((t, x) => t + x.weight, 0);
  const custs = [];
  for (let i = 1; i <= customers; i++) {
    let u = rand() * total;
    const tenant = TENANTS.find((t) => (u -= t.weight) < 0) ?? TENANTS[0];
    const first = FIRST[Math.floor(rand() * FIRST.length)];
    const last = LAST[Math.floor(rand() * LAST.length)];
    const no = String(i).padStart(5, '0');
    store.put('CUST_MST', no, {
      CUST_NO: no, TENANT_CD: tenant.code, NM_FIRST: first, NM_LAST: last,
      EMAIL_ADDR: `${first}.${last}${i}@${tenant.code.toLowerCase()}.example`.toLowerCase(),
      STAT_CD: rand() < 0.9 ? 'A' : rand() < 0.7 ? 'I' : 'S', UPD_TS: seedTs(rand),
    });
    custs.push({ no, tenant });
  }
  for (let i = 1; i <= orders; i++) {
    // Skewed: customer index ~ customers * u^3 (the first customers order most).
    const c = custs[Math.min(custs.length - 1, Math.floor(custs.length * rand() ** 3))];
    const lines = Array.from({ length: 1 + Math.floor(rand() * 4) }, () => ({ sku: `SKU-${1 + Math.floor(rand() * 500)}`, qty: 1 + Math.floor(rand() * 3), priceCents: priceOf(rand) }));
    const u = rand();
    const no = String(i).padStart(7, '0');
    store.put('ORD_HDR', no, {
      ORD_NO: no, CUST_NO: c.no, TENANT_CD: c.tenant.code, ORD_STAT: u < 0.5 ? 'O' : u < 0.9 ? 'S' : u < 0.98 ? 'X' : 'H',
      CURR_CD: c.tenant.currency, TOT_AMT: centsText(totalOf(lines)),
      LINES: lines.map((l) => `${l.sku}*${l.qty}@${centsText(l.priceCents)}`).join(';'), CRT_TS: seedTs(rand),
    });
  }
  return { customers, orders };
}

/** The monolith formats money with string arithmetic (it never used floats). */
const centsText = (c) => `${Math.floor(c / 100)}.${String(c % 100).padStart(2, '0')}`;

/** The monolith's own public JSON for an order row. */
export function legacyOrderJson(row, now) {
  return {
    id: `o-${row.ORD_NO}`,
    customerId: `c-${row.CUST_NO}`,
    tenant: row.TENANT_CD.toLowerCase(),
    status: { O: 'open', S: 'shipped', X: 'cancelled', H: 'on_hold' }[row.ORD_STAT],
    currency: row.CURR_CD,
    totalCents: parseMoney(row.TOT_AMT),
    lines: parseLines(row.LINES),
    createdAt: new Date(Date.parse(parseLegacyTs(row.CRT_TS))).toISOString(),
    servedBy: 'legacy',
    generatedAt: new Date(now).toISOString(),
  };
}

/** The monolith's own public JSON for a customer row. */
export function legacyCustomerJson(row, now) {
  return {
    id: `c-${row.CUST_NO}`,
    tenant: row.TENANT_CD.toLowerCase(),
    firstName: row.NM_FIRST,
    lastName: row.NM_LAST,
    email: row.EMAIL_ADDR,
    status: { A: 'active', I: 'inactive', S: 'suspended' }[row.STAT_CD],
    servedBy: 'legacy',
    generatedAt: new Date(now).toISOString(),
  };
}

/**
 * The record version an answer was computed from (for a write: before the
 * write). The shadow comparison needs it to tell lag from a real mismatch.
 */
const basedOn = (rec) => ({ 'x-record-version': String(rec.version), 'x-record-lsn': String(rec.lsn) });

/**
 * The orders and customers modules of the monolith.
 */
export class LegacyApp {
  /**
   * @param {object} o
   * @param {import('./store.js').ChangeLogStore} o.store
   * @param {{now(): number}} o.timers
   * @param {object} o.effects from liveEffects(payments, mailer)
   * @param {{now(): number}} [o.wallClock] for generatedAt (defaults to timers)
   */
  constructor({ store, timers, effects, wallClock }) {
    this.store = store;
    this.timers = timers;
    this.effects = effects;
    this.wall = wallClock ?? { now: () => Date.UTC(2026, 11, 17) + timers.now() };
    // The highest number of its own range: after a cutover, reverse sync also
    // puts orders with the new service's numbers into this table.
    this.nextOrderNo = store.keys('ORD_HDR').map(Number).reduce((max, n) => (n <= LEGACY_ORDER_MAX && n > max ? n : max), 0) + 1;
    this.keys = new IdempotencyKeys({ timers });
    this.name = 'legacy';
  }

  /**
   * @param {{method: string, path: string, headers?: object, body?: any}} req
   * @returns {Promise<{status: number, headers: object, body: any}>}
   */
  async handle(req) {
    try {
      return this.#route(req);
    } catch (err) {
      if (err instanceof HttpError) return response(err.status, { error: err.message }, err.headers);
      return response(500, { error: `legacy: ${err.message}` });
    }
  }

  #route(req) {
    const headers = req.headers ?? {};
    if (req.path === '/health') return response(200, { status: 'ok', service: 'legacy' });
    const { route, id, status } = matchRoute(req.method, req.path);
    if (!route) throw new HttpError(status, status === 405 ? 'method not allowed' : 'not found');
    const now = this.wall.now();
    switch (route.name) {
      case 'orders_get': {
        const rec = this.store.get('ORD_HDR', id.slice(2));
        if (!rec) throw new HttpError(404, 'order not found');
        return response(200, legacyOrderJson(rec.value, now), basedOn(rec));
      }
      case 'orders_create': {
        const input = parseCreateOrder(req.body);
        return this.keys.once(headers, input, () => this.#createOrder(input, headers, now));
      }
      case 'orders_cancel': {
        const rec = this.store.get('ORD_HDR', id.slice(2));
        if (!rec) throw new HttpError(404, 'order not found');
        if (rec.value.ORD_STAT !== 'O') throw new HttpError(409, 'only open orders can be cancelled', basedOn(rec));
        const row = { ...rec.value, ORD_STAT: 'X' };
        const w = this.store.put('ORD_HDR', row.ORD_NO, row);
        return response(200, legacyOrderJson(row, now), { ...basedOn(rec), 'x-write-lsn': String(w.lsn) });
      }
      case 'customers_get': {
        const rec = this.store.get('CUST_MST', id.slice(2));
        if (!rec) throw new HttpError(404, 'customer not found');
        return response(200, legacyCustomerJson(rec.value, now), basedOn(rec));
      }
      case 'customers_update': {
        const patch = parseCustomerPatch(req.body);
        const rec = this.store.get('CUST_MST', id.slice(2));
        if (!rec) throw new HttpError(404, 'customer not found');
        const row = { ...rec.value, UPD_TS: formatLegacyTs(new Date(now).toISOString()) };
        if (patch.email) row.EMAIL_ADDR = patch.email;
        if (patch.firstName) row.NM_FIRST = patch.firstName;
        if (patch.lastName) row.NM_LAST = patch.lastName;
        const w = this.store.put('CUST_MST', row.CUST_NO, row);
        if (patch.email && patch.email !== rec.value.EMAIL_ADDR) this.effects.mail({ to: patch.email, template: 'email-changed', by: 'legacy' });
        return response(200, legacyCustomerJson(row, now), { ...basedOn(rec), 'x-write-lsn': String(w.lsn) });
      }
      default:
        throw new HttpError(404, 'not found');
    }
  }

  #createOrder(input, headers, now) {
    const cust = this.store.get('CUST_MST', input.customerId.slice(2));
    if (!cust) throw new HttpError(422, 'unknown customer');
    if (this.nextOrderNo > LEGACY_ORDER_MAX) throw new HttpError(507, 'legacy order numbers exhausted');
    const no = String(this.nextOrderNo).padStart(7, '0');
    const row = {
      ORD_NO: no, CUST_NO: cust.value.CUST_NO, TENANT_CD: cust.value.TENANT_CD, ORD_STAT: 'O', CURR_CD: input.currency,
      TOT_AMT: centsText(totalOf(input.lines)), LINES: input.lines.map((l) => `${l.sku}*${l.qty}@${centsText(l.priceCents)}`).join(';'),
      CRT_TS: formatLegacyTs(new Date(now).toISOString()),
    };
    const w = this.store.put('ORD_HDR', no, row);
    this.nextOrderNo++;
    const purchase = headers['idempotency-key'] ?? headers['x-request-id'] ?? `legacy:${no}`;
    this.effects.charge({ orderId: `o-${no}`, customerId: input.customerId, amountCents: totalOf(input.lines), currency: input.currency, idempotencyKey: `legacy:${no}`, purchase, by: 'legacy' });
    return response(201, legacyOrderJson(row, now), { 'x-record-lsn': String(cust.lsn), 'x-write-lsn': String(w.lsn) });
  }
}
