/**
 * Wires everything together and, when run directly, starts the facade on
 * ONE port with the monolith and the two new services as separate HTTP
 * servers on free loopback ports (port 0) in the same process. The facade
 * reaches them over real HTTP through keep-alive pools.
 *
 * At start the legacy store is seeded (400 customers, 2,000 orders), CDC
 * is pinned at the legacy head, both tables are backfilled through the ACL,
 * and CDC then follows the legacy log every 50 ms. The default rules:
 * orders_get is a 10% canary with 25% of legacy reads shadowed,
 * orders_create and customers_get are shadowed (dry run), the other writes
 * stay on legacy.
 *
 *   PORT=18110 node src/index.js
 *   curl -s localhost:18110/orders/o-0000042 -H 'X-User-Id: u1'
 *   curl -s localhost:18110/admin/shadow
 *   curl -s -XPUT localhost:18110/admin/rules/orders_get -H 'content-type: application/json' -d '{"percent":50}'
 *   curl -s -XPOST localhost:18110/admin/rollback -H 'content-type: application/json' -d '{"scope":"orders"}'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { mappings } from './acl.js';
import { realTimers, systemClock } from './clock.js';
import { GROUP_TABLES } from './cutover.js';
import { Mailer, PaymentProvider, liveEffects } from './effects.js';
import { Facade } from './facade.js';
import { LegacyApp, seedLegacy } from './legacy.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { Replicator, backfill, driftKeys, verifyChecksums } from './migration.js';
import { collectFacadeGauges, facadeMetrics } from './observability.js';
import { RuleStore, makeRules } from './rules.js';
import { createAppServer, createFacadeHandler, listen, stopServer } from './service.js';
import { CustomersService, OrdersService } from './services.js';
import { Shadower } from './shadow.js';
import { ChangeLogStore } from './store.js';
import { HttpBackend } from './transport.js';

export { ChangeLogStore } from './store.js';
export { Facade } from './facade.js';
export { RuleStore, decide, makeRules } from './rules.js';
export { Shadower } from './shadow.js';
export { compareResponses, diffJson } from './diff.js';
export { Registry, percentile } from './metrics.js';
export { VirtualScheduler, mulberry32, realTimers } from './clock.js';

/** The rules `make run` starts with. */
export const DEFAULT_RUN_RULES = Object.freeze({
  orders_get: { mode: 'canary', percent: 10, shadowPercent: 25 },
  orders_create: { mode: 'shadow', shadowPercent: 100 },
  customers_get: { mode: 'shadow', shadowPercent: 100 },
});

/**
 * Stores, apps and the replicator, with nothing started.
 * @param {object} o
 * @param {object} o.timers
 * @param {{now(): number}} [o.wallClock]
 * @param {{customers?: number, orders?: number, seed?: number}} [o.seed]
 * @param {object} [o.map] ACL mappings (the float bug is injectable)
 * @param {object} [o.orderBugs] bugs of the orders service
 */
export function buildWorld({ timers, wallClock, seed = {}, map = mappings(), orderBugs = {} }) {
  const legacy = new ChangeLogStore({ name: 'legacy', timers });
  const newStore = new ChangeLogStore({ name: 'new', timers });
  seedLegacy(legacy, seed);
  const payments = new PaymentProvider();
  const mailer = new Mailer();
  const effects = liveEffects(payments, mailer);
  return {
    legacy, newStore, payments, mailer, map,
    legacyApp: new LegacyApp({ store: legacy, timers, effects, wallClock }),
    orders: new OrdersService({ store: newStore, timers, effects, wallClock, bugs: orderBugs }),
    customers: new CustomersService({ store: newStore, timers, effects, wallClock }),
    cdc: new Replicator({ source: legacy, target: newStore, map, timers, pollMs: 50 }),
  };
}

/**
 * Step 1 to 3 of the migration: pin CDC at the legacy head, backfill both
 * tables, then let CDC take over.
 * @returns {Promise<object>} backfill stats per table
 */
export async function migrate(world, timers, { workers = 4 } = {}) {
  world.cdc.startAt(world.legacy.headLsn);
  const out = {};
  for (const g of Object.keys(GROUP_TABLES)) {
    const table = GROUP_TABLES[g].legacy;
    out[table] = await backfill({ source: world.legacy, target: world.newStore, table, timers, map: world.map, workers });
  }
  return out;
}

/**
 * Migration metrics and the /admin/migration view.
 */
export function migrationStatus(world, registry, backfillStats) {
  const lag = registry.gauge('migration_cdc_lag_events', 'Legacy changes not yet applied to the new store.');
  const lagSec = registry.gauge('migration_cdc_lag_seconds', 'Age of the oldest legacy change not yet applied.');
  const events = registry.counter('migration_cdc_events_total', 'CDC events by result (applied, duplicate, stale, skipped, deadLettered).');
  const drift = registry.gauge('migration_drift_keys', 'Legacy records whose new copy is missing or older, by table.');
  const charges = registry.counter('effects_payment_charges_total', 'Real card charges by who made them (legacy, orders-svc).');
  registry.onCollect(() => {
    lag.set({}, world.cdc.lagEvents());
    lagSec.set({}, world.cdc.lagMs() / 1000);
    for (const [k, v] of Object.entries(world.cdc.stats)) if (k !== 'batches' && k !== 'crashes') events.sync({ result: k }, v);
    for (const g of Object.values(GROUP_TABLES)) drift.set({ table: g.legacy }, driftKeys({ source: world.legacy, target: world.newStore, table: g.legacy, map: world.map }));
    const by = {};
    for (const c of world.payments.charges) by[c.by] = (by[c.by] ?? 0) + 1;
    for (const [k, v] of Object.entries(by)) charges.sync({ by: k }, v);
  });
  let lastVerify = null;
  return {
    status: () => ({
      cdc: { position: world.cdc.position, legacyHead: world.legacy.headLsn, lagEvents: world.cdc.lagEvents(), lagMs: Math.round(world.cdc.lagMs()), stats: world.cdc.stats, deadLetters: world.cdc.deadLetters.slice(-10) },
      backfill: backfillStats,
      drift: Object.fromEntries(Object.values(GROUP_TABLES).map((g) => [g.legacy, driftKeys({ source: world.legacy, target: world.newStore, table: g.legacy, map: world.map })])),
      charges: world.payments.charges.length,
      lastVerify,
    }),
    verify: () => {
      lastVerify = Object.fromEntries(Object.values(GROUP_TABLES).map((g) => {
        const v = verifyChecksums({ source: world.legacy, target: world.newStore, table: g.legacy, map: world.map });
        return [g.legacy, { rows: v.rows, ranges: v.ranges, mismatchedRanges: v.mismatchedRanges, keys: v.keys.slice(0, 20), rowsHashed: v.rowsHashed, rowsCompared: v.rowsCompared }];
      }));
      return lastVerify;
    },
  };
}

/**
 * Starts the whole stack.
 * @param {object} [o]
 * @param {number} [o.port=0] the facade's port; the backends always use free ports
 * @param {string} [o.host='127.0.0.1']
 * @param {object} [o.routes] initial rules (default DEFAULT_RUN_RULES)
 * @param {object} [o.logger]
 * @param {{legacy: number, new: number}} [o.timeoutMs]
 * @param {'off'|'dry-run'|'unsafe'} [o.shadowWrites='dry-run']
 */
export async function startStack({ port = 0, host = '127.0.0.1', routes = DEFAULT_RUN_RULES, logger = silentLogger, timeoutMs = { legacy: 2000, new: 800 }, shadowWrites = 'dry-run', seed = {} } = {}) {
  const timers = realTimers;
  const world = buildWorld({ timers, wallClock: systemClock, seed });
  const backfillStats = await migrate(world, timers);
  world.cdc.start();

  const servers = { legacy: createAppServer(world.legacyApp), orders: createAppServer(world.orders), customers: createAppServer(world.customers) };
  const urls = {};
  for (const [k, s] of Object.entries(servers)) urls[k] = await listen(s, 0, '127.0.0.1');
  const pools = {
    legacy: new HttpBackend(urls.legacy, { name: 'legacy' }),
    orders: new HttpBackend(urls.orders, { name: 'orders-svc' }),
    customers: new HttpBackend(urls.customers, { name: 'customers-svc' }),
  };
  const backends = { legacy: pools.legacy, new: { orders: pools.orders, customers: pools.customers } };

  const registry = new Registry();
  const metrics = facadeMetrics(registry);
  const rules = new RuleStore(makeRules({ routes }), systemClock); // the history shows the time of day
  const shadower = new Shadower({ backendFor: (target, group) => backends.new[group], timers, metrics, writes: shadowWrites });
  const facade = new Facade({ rules, backends, timers, metrics, shadower, appliedLsn: () => world.newStore.checkpoint('cdc'), timeoutMs, logger });
  collectFacadeGauges(metrics, rules, shadower);
  const migration = migrationStatus(world, registry, backfillStats);
  const opened = registry.counter('facade_pool_connections_opened_total', 'TCP connections opened to each backend (low = keep-alive works).');
  registry.onCollect(() => {
    for (const [k, b] of Object.entries(pools)) opened.sync({ backend: k }, b.poolStats().opened);
  });

  const server = createFacadeHandlerServer({ facade, rules, shadower, registry, migration, logger, metrics, health: () => ({ backends: urls, cdcLagEvents: world.cdc.lagEvents() }) });
  const url = await listen(server, port, host);
  return {
    url, urls, server, servers, world, facade, rules, shadower, registry, pools,
    close: async () => {
      world.cdc.stop();
      for (const b of Object.values(pools)) b.close();
      await stopServer(server);
      for (const s of Object.values(servers)) await stopServer(s);
    },
  };
}

/** The facade's HTTP server. */
function createFacadeHandlerServer(o) {
  const s = http.createServer(createFacadeHandler(o));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  s.keepAliveTimeout = 65_000;
  return s;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 18110);
  const logger = createLogger({ base: { service: 'strangler-facade' } });
  const stack = await startStack({ port, host: process.env.HOST ?? '127.0.0.1', logger });
  logger.info('listening', { url: stack.url, backends: stack.urls, rules: stack.rules.current.routes });
  const stop = async () => {
    await stack.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
