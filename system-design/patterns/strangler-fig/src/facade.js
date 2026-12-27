/**
 * The strangler facade: one entry point in front of the monolith and the
 * new services. For every request it
 *
 *   1. matches the route (a fixed list; anything else is 404 or 405);
 *   2. asks the rules which backend serves it (route, tenant, user bucket);
 *   3. keeps read-your-writes: a read that carries the user's last write
 *      LSN (X-Min-Lsn) goes to legacy while the new store has not applied
 *      that write yet;
 *   4. sends it, with a per-backend timeout;
 *   5. for a read that failed on the new backend (timeout, refused, 503),
 *      falls back to legacy once. Never for a write: the write may have
 *      happened, and doing it again on legacy is a second order and a
 *      second charge;
 *   6. answers the user, then mirrors the request to the shadow target if
 *      the rules ask for it (on a later turn of the event loop, unless
 *      shadowSync);
 *   7. records metrics per route and backend, and the latency it added.
 *
 * It holds no session: the rules are a shared snapshot, the user's
 * stickiness is a hash, and the read-your-writes token travels with the
 * client. So facade instances scale out behind any load balancer. (The write
 * gate of the zero-downtime cutover and the count of writes in flight are
 * per instance: see cutover.js.)
 * @module facade
 *
 * @author Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';
import { response } from './errors.js';
import { silentLogger } from './log.js';
import { codeClass } from './observability.js';
import { decide } from './rules.js';
import { matchRoute } from './routes.js';
import { BackendError } from './transport.js';

/** Headers a client may not set on the way in (the facade owns them). */
const INTERNAL = ['x-shadow', 'x-shadow-of', 'x-min-lsn'];

export class Facade {
  /**
   * @param {object} o
   * @param {import('./rules.js').RuleStore} o.rules
   * @param {{legacy: object, new: Record<string, object>, candidate?: Record<string, object>}} o.backends new and candidate by group
   * @param {object} o.timers
   * @param {ReturnType<import('./observability.js').facadeMetrics>} o.metrics
   * @param {import('./shadow.js').Shadower} [o.shadower]
   * @param {() => number} [o.appliedLsn] newest legacy LSN applied to the new stores
   * @param {(req: object) => number} [o.overhead] modelled facade cost in ms (simulation only)
   * @param {boolean} [o.shadowSync=false] wait for the mirror before answering (the bug)
   * @param {{legacy: number, new: number}} [o.timeoutMs]
   * @param {object} [o.logger]
   * @param {() => string} [o.newId] request id generator
   */
  constructor({ rules, backends, timers, metrics, shadower = null, appliedLsn = null, overhead = null, shadowSync = false, timeoutMs = { legacy: 2000, new: 800 }, logger = silentLogger, newId = randomUUID }) {
    Object.assign(this, { rules, backends, timers, metrics, shadower, appliedLsn, overhead, shadowSync, timeoutMs, logger, newId });
    this.observers = [];
    this.inFlight = { legacy: 0, new: 0 };
    this.writesInFlight = { orders: { legacy: 0, new: 0 }, customers: { legacy: 0, new: 0 } };
    this.gates = new Map();
  }

  /**
   * Holds every write of a group at the facade (reads keep flowing) until
   * the returned function is called: the zero-downtime cutover's barrier.
   * Held writes are then routed with the rules in force at release.
   * @param {string} group
   * @returns {() => void} release
   */
  holdWrites(group) {
    let release;
    const gate = new Promise((resolve) => {
      release = resolve;
    });
    this.gates.set(group, gate);
    return () => {
      if (this.gates.get(group) === gate) this.gates.delete(group);
      release();
    };
  }

  /** @param {(e: {route: string, backend: string, status: number, failure: string|null, at: number}) => void} fn */
  observe(fn) {
    this.observers.push(fn);
  }

  /** @returns {{send: Function}} */
  backendOf(name, group) {
    return name === 'legacy' ? this.backends.legacy : this.backends[name][group];
  }

  async #send(backend, route, req) {
    const t = this.timers.now();
    this.inFlight[backend]++;
    if (route.write) this.writesInFlight[route.group][backend]++;
    let res;
    let failure = null;
    try {
      res = await this.backendOf(backend, route.group).send(req, { timeoutMs: this.timeoutMs[backend] });
      if (res.status >= 500) failure = res.status === 503 ? 'unavailable' : '5xx';
    } catch (err) {
      failure = err instanceof BackendError ? err.code : 'unavailable';
      res = response(failure === 'timeout' ? 504 : 502, { error: `${backend} backend: ${err.message}` });
    } finally {
      this.inFlight[backend]--;
      if (route.write) this.writesInFlight[route.group][backend]--;
    }
    const ms = this.timers.now() - t;
    this.metrics.duration.observe({ route: route.name, backend }, ms / 1000);
    if (failure) this.metrics.backendErrors.inc({ route: route.name, backend, kind: failure });
    for (const fn of this.observers) fn({ route: route.name, group: route.group, backend, status: res.status, failure, at: this.timers.now() });
    return { res, ms, failure };
  }

  /**
   * Handles one public request.
   * @param {{method: string, path: string, headers?: object, body?: any}} req headers lower-case
   * @returns {Promise<{status: number, headers: object, body: any}>}
   */
  async handle(req) {
    const t0 = this.timers.now();
    const inHeaders = req.headers ?? {};
    const requestId = inHeaders['x-request-id'] ?? this.newId();
    const { route, status } = matchRoute(req.method, req.path);
    if (!route) return response(status, { error: status === 405 ? 'method not allowed' : 'not found' }, { 'x-request-id': requestId });

    let heldMs = 0;
    while (route.write && this.gates.has(route.group)) {
      const th = this.timers.now();
      await this.gates.get(route.group);
      heldMs += this.timers.now() - th;
    }
    const rules = this.rules.current;
    const who = { userId: inHeaders['x-user-id'] ?? 'anonymous', tenant: inHeaders['x-tenant-id'] ?? '', requestId };
    let d = decide(rules, route.name, who);
    const minLsn = Number(inHeaders['x-min-lsn'] ?? 0);
    if (d.backend === 'new' && !route.write && minLsn > 0 && this.appliedLsn && this.appliedLsn() < minLsn) {
      d = { ...d, backend: 'legacy', reason: 'rw_token', shadow: null };
      this.metrics.staleReadsPrevented.inc({ route: route.name });
    }
    this.metrics.decisions.inc({ route: route.name, reason: d.reason });
    if (this.overhead) await this.timers.sleep(this.overhead(req));

    const headers = Object.fromEntries(Object.entries(inHeaders).filter(([k]) => !INTERNAL.includes(k)));
    headers['x-request-id'] = requestId;
    const fwd = { method: req.method, path: req.path, headers, body: req.body };

    let backend = d.backend;
    let { res, ms, failure } = await this.#send(backend, route, fwd);
    let backendMs = ms;
    let fellBack = null;
    if (backend === 'new' && failure && failure !== '5xx' && !route.write && rules.routes[route.name].fallback) {
      fellBack = failure;
      this.metrics.fallbacks.inc({ route: route.name, reason: failure });
      backend = 'legacy';
      ({ res, ms, failure } = await this.#send(backend, route, fwd));
      backendMs += ms;
    }
    this.metrics.requests.inc({ route: route.name, backend, code: codeClass(res.status) });

    let mirror = null;
    if (d.shadow && backend === 'legacy' && this.shadower && !failure && res.headers?.['idempotent-replayed'] === undefined) {
      const start = () => this.shadower.mirror({ route: route.name, req: fwd, legacyRes: res, target: d.shadow });
      // Deferred: the caller writes the user's answer first, then the mirror is sent.
      mirror = new Promise((resolve) => this.timers.defer(() => resolve(start())));
      if (this.shadowSync) await mirror;
    }

    const out = { ...res.headers };
    for (const h of ['x-record-version', 'x-record-lsn', 'x-source-version', 'x-applied-lsn', 'x-write-lsn', 'content-length', 'content-type', 'connection', 'keep-alive', 'date', 'transfer-encoding']) delete out[h];
    out['x-request-id'] = requestId;
    out['x-backend'] = backend;
    out['x-route'] = route.name;
    out['x-rule-version'] = String(rules.version);
    // The read-your-writes token for the client (in a browser, a cookie).
    if (backend === 'legacy' && res.headers?.['x-write-lsn']) out['x-min-lsn'] = String(res.headers['x-write-lsn']);
    const addedMs = this.timers.now() - t0 - backendMs;
    this.metrics.added.observe({ route: route.name }, Math.max(0, addedMs) / 1000);
    this.logger.info('request', {
      requestId, route: route.name, backend, reason: d.reason, status: res.status, ruleVersion: rules.version,
      ...(fellBack ? { fallbackFrom: 'new', fallbackReason: fellBack } : {}), ...(d.shadow ? { shadow: d.shadow } : {}),
    });
    return { status: res.status, headers: out, body: res.body, meta: { backend, reason: d.reason, addedMs, heldMs, mirror } };
  }
}
