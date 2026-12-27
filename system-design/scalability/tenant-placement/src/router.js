/**
 * The tenant router: finds the server of a customer in a map that it holds in memory, signs the call, and sends it.
 * A request never waits for the planner, and never for the map store as long as the map is right.
 *
 * The map may be old. That is not an error: a server that does not host the customer refuses, does nothing, and says
 * where the customer went if it knows. What was refused in this way may be sent again, a write as well.
 * @module router
 *
 * @author Animesh Kumar Dubey
 */

import { Breaker } from './breaker.js';
import { Refused } from './errors.js';
import { MERGE, parse } from './invoicing.js';
import { signCall } from './keys.js';
import { raise } from './net.js';
import { unitOf, whyNot } from './placement-map.js';

/** The customer was cut into other units while a request for all of them was on its way. */
const RECUT = Symbol('recut');

const down = (server) => Object.assign(new Refused(503, 'server_down', 'your server is down, we are on it', { retryAfter: 1 }), { server });

/** Routes requests with a copy of the map. */
export class Router {
  /**
   * @param {object} o
   * @param {() => Promise<object>} o.fetchMap asks the map store; only used in the background or after a refusal
   * @param {{call: Function}} o.net
   * @param {string} o.key signs calls
   * @param {object} o.timers
   * @param {number} [o.holdEveryMs] how often a customer that is being switched is tried again
   * @param {number} [o.mapWaitMs] how long a request may wait for a newer map, when it needs one
   * @param {number} [o.fairTryMs] a call that had less time than this and got no answer does not count against the server
   * @param {object} [o.breaker] options of Breaker
   */
  constructor({ fetchMap, net, key, timers, holdEveryMs = 10, mapWaitMs = 200, fairTryMs = 200, breaker = {} }) {
    Object.assign(this, { fetchMap, net, key, timers, holdEveryMs, mapWaitMs, fairTryMs, breakerOptions: breaker });
    this.map = null;
    this.breakers = new Map();
    this.fetching = null;
    this.stats = { redirects: 0, held: 0, readsRepeated: 0, mapsRefused: 0, fetches: 0 };
  }

  /** Asks for a newer map. Everybody who needs one at the same moment shares the question. Never throws. */
  refresh() {
    this.fetching ??= (async () => {
      this.stats.fetches++;
      try {
        const next = await this.fetchMap();
        const why = this.#check(next);
        if (why === null) this.map = next;
        else if (why !== 'not newer') this.stats.mapsRefused++;
      } catch {
        // The store is away: go on with the map that we have.
      }
      this.fetching = null;
    })();
    return this.fetching;
  }

  /** A map can be broken in ways that the check has not thought of. That is a bad map too, and somebody has to hear of it. */
  #check(next) {
    try {
      return whyNot(next, this.map);
    } catch {
      return 'not a map';
    }
  }

  /**
   * For a request that cannot go on with this map. If another request has brought a newer one meanwhile, that is
   * enough. A map store that hangs must not hold anybody for long.
   */
  async #newerMap(used) {
    if (this.map !== used) return;
    let cancel;
    const enough = new Promise((resolve) => {
      cancel = this.timers.after(this.mapWaitMs, resolve);
    });
    await Promise.race([this.refresh(), enough]);
    cancel();
  }

  /** The entry of a customer. Someone who signed up a second ago may not be in this copy yet. */
  async tenant(name) {
    // Twice, because the first time the answer to somebody else's question may be on its way, from before the sign-up.
    for (let i = 0; i < 2 && !this.#knows(name); i++) await this.#newerMap(this.map);
    return this.#entry(name);
  }

  #knows(name) {
    return this.map !== null && Object.hasOwn(this.map.tenants, name);
  }

  #entry(name) {
    if (!this.#knows(name)) throw new Refused(404, 'unknown_customer', 'there is no such customer');
    return this.map.tenants[name];
  }

  /** Whether the customer has a server of their own; decides about the limit. */
  onOwnServer(entry) {
    return this.map.units[entry.units[0]].own;
  }

  /**
   * Serves a request for a customer.
   * @param {{tenant: string, method: string, path: string, query: string, body: string, idempotencyKey?: string, requestId: string, deadline: number}} r
   * @returns {Promise<{status: number, body: object, server: string}>}
   */
  async forward(r) {
    const op = parse(r);
    await this.tenant(r.tenant);
    if (op.branch !== null) return this.#toBranch(r, op);
    for (;;) {
      const answer = await this.#everywhere(r, op);
      if (answer !== RECUT) return answer;
    }
  }

  #toBranch(r, op) {
    return this.#send(r, op, () => {
      const entry = this.#entry(r.tenant); // looked up before each attempt: the customer may have been split since the last one
      const unit = unitOf(entry, op.branch);
      if (op.name === 'move' && unitOf(entry, op.body.branch) !== unit) {
        // Two servers, so no single commit. A saga could do it in steps; to pretend would be worse than to refuse.
        throw new Refused(409, 'two_places', `${op.branch} and ${op.body.branch} live on different servers: write a new invoice and cancel the old one`);
      }
      return unit;
    });
  }

  /** A list or a sum over the whole customer: one call, or one to every part. */
  async #everywhere(r, op) {
    const { units } = this.#entry(r.tenant);
    // After a refusal the map may say that the customer has other units now. One of them alone would be an answer
    // that looks right and is only a part.
    const same = () => this.#entry(r.tenant).units.join() === units.join();
    const answers = await Promise.all(units.map((unit) => this.#send(r, op, () => (same() ? unit : RECUT))));
    if (answers.includes(RECUT)) return RECUT;
    if (answers.length === 1) return answers[0];
    return { status: 200, body: MERGE[op.name](answers.map((a) => a.body), op), server: answers.map((a) => a.server).join('+') };
  }

  async #send(r, op, pick) {
    let refreshes = 0;
    let repeated = false;
    let held = false;
    for (;;) {
      const unit = pick();
      if (unit === RECUT) return RECUT;
      const used = this.map;
      const { server, epoch } = used.units[unit];
      const now = this.timers.now();
      const left = r.deadline - now;
      if (left <= 0) throw Object.assign(new Refused(504, 'timeout', 'no answer in time, and nothing was done'), { server });
      const breaker = this.#breaker(server);
      if (!breaker.allows(now)) throw down(server);
      const call = signCall(this.key, {
        server, time: now, deadline: r.deadline, requestId: r.requestId, tenant: r.tenant, unit, epoch, method: r.method, path: r.path, query: r.query,
        body: r.body, idempotencyKey: r.idempotencyKey,
      });
      let answer;
      try {
        answer = await this.net.call(server, call, left);
        breaker.answered();
      } catch (err) {
        // A request that was held may have a millisecond left for its last try. That it gets no answer says nothing
        // about the server, and five of them must not take it away from the neighbours who live there.
        if (!err.timedOut || left >= this.fairTryMs) breaker.silent(this.timers.now());
        if (err.nothingDone) {
          // Not reached: down, or closed because its last customer has moved away. A newer map knows which.
          if (refreshes++ < 2) await this.#newerMap(used);
          if (this.#still(r.tenant, unit, server)) throw down(server);
          continue;
        }
        if (!op.write && !repeated && !err.timedOut) {
          repeated = true;
          this.stats.readsRepeated++;
          continue;
        }
        const status = err.timedOut ? 504 : 502;
        throw Object.assign(new Refused(status, 'no_answer', op.write ? 'we do not know whether this was done: send it again with the same Idempotency-Key' : 'no answer'), { nothingDone: !op.write, server });
      }
      const code = answer.nothingDone ? answer.body.error : null;
      if ((code === 'moved' || code === 'not_here') && refreshes < 2) {
        this.stats.redirects++;
        // First what the old server knows, then the map store.
        if (refreshes++ > 0 || !this.#adopt(unit, answer.more?.movedTo)) await this.#newerMap(used);
        continue;
      }
      if (code === 'moved' || code === 'not_here') throw new Refused(503, 'moving', 'your data is being moved, try again', { retryAfter: 1 });
      if (code === 'paused') {
        if (!held) this.stats.held++;
        held = true;
        await this.timers.sleep(this.holdEveryMs);
        continue;
      }
      return { ...raise(answer, server), server };
    }
  }

  /** Whether the map still sends this unit to this server. */
  #still(tenant, unit, server) {
    return this.#entry(tenant).units.includes(unit) && this.map.units[unit].server === server;
  }

  /** Takes over one line of the map from a server. That server is only believed as far as to ask another one, which checks for itself. */
  #adopt(unit, to) {
    const known = this.map.units[unit];
    if (!to?.server || !known || to.epoch <= known.epoch || !this.map.servers.includes(to.server)) return false;
    // A copy with one line changed: other requests may be reading the old one right now.
    this.map = { ...this.map, units: { ...this.map.units, [unit]: { ...known, server: to.server, epoch: to.epoch, own: to.own } } };
    return true;
  }

  #breaker(server) {
    if (!this.breakers.has(server)) this.breakers.set(server, new Breaker(this.breakerOptions));
    return this.breakers.get(server);
  }
}
