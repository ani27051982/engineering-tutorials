/**
 * The new services that take over the monolith's orders and customers
 * modules. They own new stores with the clean domain model (filled by the
 * migration through the ACL) and serve the same public API as the monolith.
 *
 * Shadow requests: when the facade mirrors a request it sets
 * `X-Shadow: dry-run`. The service then runs the whole request (validation,
 * totals, the answer) against dry-run effects and does not write its store,
 * so the answer can be compared and nothing leaves the system.
 *
 * `bugs` switches on mistakes the lesson needs to show:
 *   eurCrash    version 2's new money formatting throws for EUR orders (500),
 *               the bug introduced in the 10% stage of the rollout simulation
 * @module services
 *
 * @author Animesh Kumar Dubey
 */

import { dryRunEffects } from './effects.js';
import { HttpError, response } from './errors.js';
import { IdempotencyKeys } from './idempotency.js';
import { NEW_ORDER_START } from './legacy.js';
import { matchRoute, parseCreateOrder, parseCustomerPatch, totalOf } from './routes.js';

/** Public JSON of a domain order (new code: lines sorted by SKU, timestamps without milliseconds). */
export function orderJson(o, now, servedBy) {
  return {
    id: o.id,
    customerId: o.customerId,
    tenant: o.tenant,
    status: o.status,
    currency: o.currency,
    totalCents: o.totalCents,
    lines: [...o.lines].sort((a, b) => (a.sku < b.sku ? -1 : a.sku > b.sku ? 1 : a.priceCents - b.priceCents)),
    createdAt: o.createdAt,
    servedBy,
    generatedAt: new Date(now).toISOString(),
  };
}

/** Public JSON of a domain customer. */
export function customerJson(c, now, servedBy) {
  return { id: c.id, tenant: c.tenant, firstName: c.name.first, lastName: c.name.last, email: c.email, status: c.status, servedBy, generatedAt: new Date(now).toISOString() };
}

const isoSecond = (ms) => new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');

/** The legacy version an answer was computed from, for the shadow comparison. */
const copyOf = (rec) => ({ 'x-source-version': String(rec.sourceVersion) });

/** Shared plumbing of both services. */
class NewService {
  constructor({ name, store, timers, effects, version = 'v1', bugs = {}, wallClock }) {
    Object.assign(this, { name, store, timers, liveEffects: effects, version, bugs });
    this.wall = wallClock ?? { now: () => Date.UTC(2026, 11, 17) + timers.now() };
    this.stats = { requests: 0, shadowRequests: 0, errors: 0 };
  }

  /**
   * @param {{method: string, path: string, headers?: object, body?: any}} req
   * @returns {Promise<{status: number, headers: object, body: any}>}
   */
  async handle(req) {
    const headers = req.headers ?? {};
    const shadow = headers['x-shadow'] === 'dry-run';
    this.stats.requests++;
    if (shadow) this.stats.shadowRequests++;
    let r;
    try {
      if (req.path === '/health') return response(200, { status: 'ok', service: this.name, version: this.version });
      const { route, id, status } = matchRoute(req.method, req.path);
      if (!route) throw new HttpError(status, status === 405 ? 'method not allowed' : 'not found');
      const effects = shadow ? dryRunEffects() : this.liveEffects;
      r = this.route(route.name, id, req, { headers, shadow, effects, now: this.wall.now() });
    } catch (err) {
      this.stats.errors++;
      if (err instanceof HttpError) r = response(err.status, { error: err.message }, err.headers);
      else r = response(500, { error: `${this.name}: ${err.message}` });
    }
    r.headers['x-service-version'] = this.version;
    // How fresh this store is: the newest legacy LSN that CDC applied here
    // (on a 404 too: "not found yet" and "not found" differ only by this).
    r.headers['x-applied-lsn'] = String(this.store.checkpoint('cdc'));
    if (shadow) r.headers['x-shadow'] = 'dry-run';
    return r;
  }

  /** A write to this service's store, skipped for a dry-run request. */
  write(table, key, value, shadow) {
    if (shadow) return { version: 0, lsn: 0 };
    return this.store.put(table, key, value);
  }
}

/** The new orders service. */
export class OrdersService extends NewService {
  constructor(o) {
    super({ name: 'orders-svc', ...o });
    let max = NEW_ORDER_START - 1;
    for (const k of this.store.keys('orders')) max = Math.max(max, Number(k.slice(2)));
    this.nextOrderNo = max + 1;
    this.keys = new IdempotencyKeys({ timers: this.timers });
  }

  route(name, id, req, { headers, shadow, effects, now }) {
    switch (name) {
      case 'orders_get': {
        const rec = this.store.get('orders', id);
        if (!rec) throw new HttpError(404, 'order not found');
        return response(200, this.#json(rec.value, now), copyOf(rec));
      }
      case 'orders_create': {
        const input = parseCreateOrder(req.body);
        const create = () => this.#create(input, { headers, shadow, effects, now });
        // A dry run computes a fresh answer: it neither uses up nor reads a key.
        return shadow ? create() : this.keys.once(headers, input, create);
      }
      case 'orders_cancel': {
        const rec = this.store.get('orders', id);
        if (!rec) throw new HttpError(404, 'order not found');
        if (rec.value.status !== 'open') throw new HttpError(409, 'only open orders can be cancelled', copyOf(rec));
        const order = { ...rec.value, status: 'cancelled' };
        const w = this.write('orders', id, order, shadow);
        return response(200, this.#json(order, now), { ...copyOf(rec), 'x-write-lsn': String(w.lsn) });
      }
      default:
        throw new HttpError(404, 'not found');
    }
  }

  #create(input, { headers, shadow, effects, now }) {
    const cust = this.store.get('customers', input.customerId);
    if (!cust) throw new HttpError(422, 'unknown customer');
    // Disjoint id ranges: legacy and the new service can both create
    // orders during the canary without colliding.
    const id2 = `o-${String(shadow ? this.nextOrderNo : this.nextOrderNo++).padStart(7, '0')}`;
    const order = { id: id2, customerId: input.customerId, tenant: cust.value.tenant, status: 'open', currency: input.currency, totalCents: totalOf(input.lines), lines: input.lines, createdAt: isoSecond(now) };
    const body = this.#json(order, now);
    const w = this.write('orders', id2, order, shadow);
    const purchase = headers['idempotency-key'] ?? headers['x-request-id'] ?? id2;
    effects.charge({ orderId: id2, customerId: order.customerId, amountCents: order.totalCents, currency: order.currency, idempotencyKey: `${this.name}:${id2}`, purchase, by: this.name, shadow });
    return response(201, body, { 'x-write-lsn': String(w.lsn) });
  }

  #json(order, now) {
    if (this.bugs.eurCrash && order.currency === 'EUR') {
      // Version 2 moved money formatting to a locale table that only had en-US.
      throw new Error('no money format for locale de-DE');
    }
    return orderJson(order, now, this.name);
  }
}

/** The new customers service. */
export class CustomersService extends NewService {
  constructor(o) {
    super({ name: 'customers-svc', ...o });
  }

  route(name, id, req, { shadow, effects, now }) {
    switch (name) {
      case 'customers_get': {
        const rec = this.store.get('customers', id);
        if (!rec) throw new HttpError(404, 'customer not found');
        return response(200, customerJson(rec.value, now, this.name), copyOf(rec));
      }
      case 'customers_update': {
        const patch = parseCustomerPatch(req.body);
        const rec = this.store.get('customers', id);
        if (!rec) throw new HttpError(404, 'customer not found');
        const c = { ...rec.value, name: { ...rec.value.name }, updatedAt: isoSecond(now) };
        if (patch.email) c.email = patch.email;
        if (patch.firstName) c.name.first = patch.firstName;
        if (patch.lastName) c.name.last = patch.lastName;
        const w = this.write('customers', id, c, shadow);
        if (patch.email && patch.email !== rec.value.email) effects.mail({ to: patch.email, template: 'email-changed', by: this.name, shadow });
        return response(200, customerJson(c, now, this.name), { ...copyOf(rec), 'x-write-lsn': String(w.lsn) });
      }
      default:
        throw new HttpError(404, 'not found');
    }
  }
}
