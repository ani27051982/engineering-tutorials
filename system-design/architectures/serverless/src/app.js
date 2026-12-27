/**
 * Wires one serverless app: the platform with the shop's functions, the
 * database behind a proxy (or direct per-instance pools), the async
 * invoker with its dead-letter queue, the payments queue and its poller,
 * and the workflow engine. The HTTP server, the worked examples and the
 * tests all build the app here, on a real or a virtual clock.
 * @module app
 *
 * @author Animesh Kumar Dubey
 */

import { AsyncInvoker, DeadLetterQueue } from './async.js';
import { mulberry32 } from './clock.js';
import { ConnectionProxy, Database, DirectPools } from './db.js';
import { CHECKOUT, createServices, functionDefs } from './functions.js';
import { silentLogger } from './log.js';
import { Orchestrator } from './orchestrator.js';
import { Platform } from './platform.js';
import { EventSourceMapping, MessageQueue } from './queue.js';

/**
 * @param {object} o
 * @param {{now(): number, after: Function, cancel: Function}} o.clock
 * @param {'sim'|'real'} [o.profile]
 * @param {number} [o.seed]
 * @param {number} [o.accountLimit]
 * @param {'proxy'|'direct'} [o.dbMode]
 * @param {number} [o.dbMaxConnections]
 * @param {number} [o.proxyConnections]
 * @param {number} [o.poolSize] direct mode
 * @param {string} [o.chargeMode] naive | eventual | store | store+key
 * @param {object} [o.payments] the payments queue and poller: partitions, visibilityTimeoutMs, maxReceives, batchSize, maxConcurrency,
 *   (the visibility timeout is six times the charge function's timeout unless given),
 *   retryDelayMs (when a failed record is retried; null = after the visibility timeout)
 * @param {object} [o.asyncOptions] AsyncInvoker options (maxRetries, retryDelaysMs, maxEventAgeMs)
 * @param {object} [o.logger]
 * @param {(report: object) => void} [o.onReport]
 * @param {() => string} [o.makeId]
 */
export function createApp({
  clock, profile = 'real', seed = 1, accountLimit = 1000, dbMode = 'proxy', dbMaxConnections = 100, proxyConnections = 20, poolSize = 10,
  chargeMode = 'store+key', payments = {}, asyncOptions = {}, logger = silentLogger, onReport = null, makeId = null, leaseMs = 10_000,
}) {
  const rand = mulberry32(seed);
  const db = new Database({ maxConnections: dbMaxConnections, connectMs: profile === 'sim' ? 25 : 1 });
  const strategy = dbMode === 'direct' ? new DirectPools({ db, poolSize }) : new ConnectionProxy({ db, clock, maxConnections: proxyConnections, borrowTimeoutMs: 2000 });
  const services = createServices({ clock, chargeMode, leaseMs });
  const platform = new Platform({ clock, rand, accountLimit, db: strategy, services, logger, onReport, makeId });
  for (const def of functionDefs({ profile, services })) platform.register(def);
  const dlq = new DeadLetterQueue('async.dlq');
  const invoker = new AsyncInvoker({ platform, clock, rand: mulberry32(seed + 1), dlq, ...asyncOptions });
  // Six times the function's timeout: room for the batch to be throttled and retried before the queue
  // takes it for lost. Read from the function, so that a longer timeout cannot leave this one behind.
  const p = { partitions: 4, visibilityTimeoutMs: 6 * platform.fn('charge').timeoutMs, maxReceives: 5, batchSize: 10, maxConcurrency: 10, retryDelayMs: 1000, ...payments };
  const paymentsQueue = new MessageQueue({ name: 'payments', clock, partitions: p.partitions, visibilityTimeoutMs: p.visibilityTimeoutMs, maxReceives: p.maxReceives });
  services.queues.payments = paymentsQueue;
  const esm = new EventSourceMapping({ queue: paymentsQueue, platform, functionName: 'charge', clock, rand: mulberry32(seed + 2), batchSize: p.batchSize, maxConcurrency: p.maxConcurrency, retryDelayMs: p.retryDelayMs }).start();
  const orchestrator = new Orchestrator({ platform, clock, logger });
  return {
    clock, platform, services, db, dbStrategy: strategy, invoker, dlq, queues: { payments: paymentsQueue }, pollers: { payments: esm }, orchestrator,
    workflows: { checkout: CHECKOUT },
    stop() {
      esm.stop();
      paymentsQueue.stop();
      invoker.stop();
      orchestrator.stop();
      platform.stop();
    },
  };
}
