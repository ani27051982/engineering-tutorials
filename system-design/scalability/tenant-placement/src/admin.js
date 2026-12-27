/**
 * The admin side: what the operators see and may do. It has a port, logins and a key of its own; a customer's login
 * opens nothing here. Every attempt to change something is written down, the refused ones too.
 *
 *   viewer    reads: the placement, the usage of a customer, the moves, what the planner would do, the audit log
 *   operator  also carries out: a round of the planner, one move, a break in the planning; and breaks servers (lab)
 * @module admin
 *
 * @author Animesh Kumar Dubey
 */

import { Refused } from './errors.js';
import { checkLogin } from './keys.js';
import { Ledger } from './placement-map.js';
import { Planner } from './planner.js';
import { SIZES, fullest } from './resources.js';

/** Entries that are kept in memory. A real one goes to a store that operators cannot change. */
const AUDIT_KEPT = 1000;
/**
 * How many of them may be attempts without a valid login. Anybody who reaches the port can make those, and must not
 * be able to push out what an operator has done, nor to fill the 100 entries that `GET /admin/audit` shows.
 */
const STRANGERS_KEPT = 50;
const NOBODY = 'nobody';

const round3 = (n) => Math.round(n * 1000) / 1000;

/** Handles requests of operators. */
export class Admin {
  /** @param {import('./platform.js').Platform} platform @param {{lab?: {kill: Function, restart: Function}}} [o] `lab` can break servers */
  constructor(platform, { lab = null } = {}) {
    Object.assign(this, { platform, lab });
    this.audit = [];
  }

  /** @returns {Promise<{status: number, body: object}>} */
  async handle({ method, path, headers, body }) {
    const now = this.platform.timers.now();
    let who = NOBODY;
    let outcome = 'done';
    try {
      const claims = checkLogin(this.platform.keys.admin, headers.authorization, { aud: 'admin', now });
      who = claims.sub;
      if (method !== 'GET' && claims.role !== 'operator') throw new Refused(403, 'role', `this needs the role operator, ${who} is ${claims.role}`);
      return { status: 200, body: await this.#do(method, path, body) };
    } catch (err) {
      const refused = err instanceof Refused ? err : new Refused(500, 'internal', err.message); // operators may see why
      outcome = refused.code;
      return { status: refused.status, body: { error: refused.code, message: refused.message } };
    } finally {
      if (method !== 'GET' || outcome === 'login') this.#write({ at: now, who, did: `${method} ${path}`, outcome });
    }
  }

  #write(entry) {
    this.audit.push(entry);
    const strangers = this.audit.filter((e) => e.who === NOBODY);
    if (strangers.length > STRANGERS_KEPT) this.audit.splice(this.audit.indexOf(strangers[0]), 1);
    if (this.audit.length > AUDIT_KEPT) this.audit.shift();
  }

  async #do(method, path, text) {
    const p = this.platform;
    const [, , what, id, action] = path.split('/');
    const route = `${method} ${[what, id && ':id', action].filter(Boolean).join('/')}`;
    if (route === 'GET placement') return this.#placement();
    if (route === 'GET usage/:id') return this.#usage(id);
    if (route === 'GET moves') return { moves: [...p.store.moves.values()].slice(-100) };
    if (route === 'GET plan') return this.#preview();
    if (route === 'GET audit') return { audit: this.audit.slice(-100) };
    if (route === 'POST plan') return { move: await p.round(), problems: p.problems };
    if (route === 'POST moves') return this.#move(text);
    if (route === 'POST planner/:id') return this.#planner(id);
    if (route === 'POST servers/:id/kill' && this.lab) return this.#server(id, () => this.lab.kill(id), 'down');
    if (route === 'POST servers/:id/restart' && this.lab) return this.#server(id, () => this.lab.restart(id), 'up');
    throw new Refused(404, 'not_found', 'no such page');
  }

  #placement() {
    const { map } = this.platform.store;
    const ledger = new Ledger(map, this.platform.store.openMoves());
    const servers = Object.entries(map.servers).map(([id, s]) => {
      const { resource, share } = fullest(ledger.load.get(id), SIZES[s.size]);
      return { id, ...s, up: this.platform.servers.get(id).up, booked: round3(share), of: resource, customers: Object.values(map.units).filter((u) => u.server === id).length };
    });
    return { version: map.version, servers, units: Object.fromEntries(Object.entries(map.units).map(([name, u]) => [name, { server: u.server, copy: u.copy, epoch: u.epoch, cores: round3(u.need.cpu) }])) };
  }

  /** What the planner would do if it had to act now. A planner of its own, so that looking does not count as a round. */
  #preview() {
    const { planner, store, timers, meter } = this.platform;
    const now = timers.now();
    return new Planner({ ...planner.limits, confirm: 1 }).round(store.read(), store.openMoves(), { now, shares: (unit) => meter.branchShares(unit, now) });
  }

  /** What a customer used and asked for, for the runbook and for the bill. */
  #usage(tenant) {
    const { store, meter, timers } = this.platform;
    if (!Object.hasOwn(store.map.tenants, tenant)) throw new Refused(404, 'unknown_customer', 'there is no such customer');
    return {
      tenant, plan: store.map.tenants[tenant].plan,
      units: store.map.tenants[tenant].units.map((unit) => ({
        unit, server: store.map.units[unit].server, booked: store.map.units[unit].need, recentCores: round3(meter.recentCpu(unit, timers.now())),
        branches: Object.fromEntries(Object.entries(meter.branchShares(unit, timers.now())).map(([b, s]) => [b, round3(s)])),
      })),
    };
  }

  /** One move by hand, through the same store and mover as the planner's. */
  async #move(text) {
    const { store } = this.platform;
    let plan;
    try {
      plan = JSON.parse(text);
    } catch {
      throw new Refused(400, 'bad_request', 'the body must be JSON: {"unit": "acme", "to": "s2", "copy": "s3"}');
    }
    const { unit, to, copy = null } = plan ?? {};
    // A list with one name in it finds the same entry as the name, and then no server knows such a unit.
    if (typeof unit !== 'string' || !Object.hasOwn(store.map.units, unit)) throw new Refused(404, 'unknown_unit', 'there is no such unit');
    if (typeof to !== 'string' || (copy !== null && typeof copy !== 'string')) throw new Refused(400, 'bad_request', '"to" and "copy" are names of servers');
    const u = store.map.units[unit];
    const target = { unit, server: to, copy, need: u.need, gb: u.gb };
    return this.platform.carryOut({ start: [], unit, targets: [target], branches: null, reason: 'by hand' });
  }

  #planner(id) {
    if (id !== 'on' && id !== 'off') throw new Refused(404, 'not_found', 'the planner is on or off');
    this.platform.plannerOn = id === 'on';
    return { planner: id };
  }

  async #server(id, act, state) {
    if (!this.platform.servers.has(id)) throw new Refused(404, 'unknown_server', 'there is no such server');
    await act();
    return { server: id, state };
  }
}
