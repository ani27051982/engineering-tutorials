/**
 * The facade and its backends in one process on a (virtual) clock, with
 * fixed latencies: what the worked examples and most tests use.
 * @module local
 *
 * @author Animesh Kumar Dubey
 */

import { Facade } from './facade.js';
import { Registry } from './metrics.js';
import { collectFacadeGauges, facadeMetrics } from './observability.js';
import { RuleStore, makeRules } from './rules.js';
import { Shadower } from './shadow.js';
import { LocalBackend } from './transport.js';

/**
 * @param {object} world from buildWorld()
 * @param {object} timers
 * @param {object} [o]
 * @param {object} [o.routes] initial rules per route
 * @param {{legacy?: number, new?: number}} [o.latencyMs]
 * @param {object} [o.shadow] Shadower options (writes, maxInFlight, rules...)
 * @param {object} [o.facade] extra Facade options (shadowSync, timeoutMs...)
 * @param {(name: string) => ((req: object) => string|null)} [o.faults] fault injector per backend name
 */
export function localStack(world, timers, { routes = {}, latencyMs = {}, shadow = {}, facade = {}, faults = () => () => null } = {}) {
  const lat = { legacy: 15, new: 6, ...latencyMs };
  const mk = (app, name, ms) => new LocalBackend({ app, timers, name, latency: typeof ms === 'function' ? ms : () => ms, fault: faults(name) });
  const backends = {
    legacy: mk(world.legacyApp, 'legacy', lat.legacy),
    new: { orders: mk(world.orders, 'orders-svc', lat.new), customers: mk(world.customers, 'customers-svc', lat.new) },
  };
  backends.candidate = backends.new;
  const registry = new Registry();
  const metrics = facadeMetrics(registry);
  const rules = new RuleStore(makeRules({ routes }), timers);
  const shadower = new Shadower({ backendFor: (target, group) => backends[target][group], timers, metrics, ...shadow });
  let n = 0;
  const f = new Facade({ rules, backends, timers, metrics, shadower, appliedLsn: () => world.newStore.checkpoint('cdc'), newId: () => `req-${++n}`, ...facade });
  collectFacadeGauges(metrics, rules, shadower);
  return { facade: f, rules, shadower, backends, metrics, registry };
}

/** A GET request object. */
export const get = (path, headers = {}) => ({ method: 'GET', path, headers });
/** A request with a JSON body. */
export const send = (method, path, body, headers = {}) => ({ method, path, headers, body });
