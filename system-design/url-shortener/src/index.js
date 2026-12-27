/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=18003 INSTANCE_ID=i1 ADMIN_TOKEN=secret CODE_KEY=long-random-text node src/index.js
 *   curl -s -XPOST localhost:18003/shorten -H 'content-type: application/json' -d '{"url":"https://example.com"}'
 *
 * Two wirings:
 * - buildApp: the basic lesson (Snowflake codes, LRU cache-aside, one
 *   in-memory database, clicks counted inline).
 * - buildScaledApp: what `make run` starts. KGS ranges + Feistel codes,
 *   sharded and replicated storage, TTL + negative read cache, per-IP rate
 *   limits, blocked domains, click events through a batched async
 *   pipeline, metrics and structured logs.
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { DomainBlocklist, RateLimiter } from './abuse.js';
import { ClickAnalytics } from './analytics.js';
import { ClickBroker, ClickConsumer, ClickProducer } from './clicks.js';
import { systemClock } from './clock.js';
import { FeistelCodec, RangeAllocator, RangeIdSource, rangeCodes } from './keygen.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { TieredReadCache } from './readcache.js';
import { UrlShortener, createServer } from './service.js';
import { ShardedStore } from './sharding.js';
import { SnowflakeGenerator } from './snowflake.js';
import { CachedStore, SlowStore } from './store.js';

export * as base62 from './base62.js';
export { estimate as estimateCapacity } from './capacity.js';
export { ClickAnalytics } from './analytics.js';
export { ManualClock, systemClock } from './clock.js';
export { LRUCache } from './lru.js';
export { UrlShortener, createHandler, createServer } from './service.js';
export { SnowflakeGenerator, decompose } from './snowflake.js';
export { CachedStore, SlowStore } from './store.js';

/** The run port of this lesson (`make run`, `make run-all`). */
export const DEFAULT_PORT = 18003;
/** Public, because it is in this file: codes made with it can be turned back into ids by anyone. */
export const DEV_CODE_KEY = 'dev-only-key-change-me';
/** How long a stopping server waits for open requests before it closes their connections. */
export const SHUTDOWN_GRACE_MS = 5000;

/**
 * Builds the basic service with in-memory storage.
 * @param {object} [options]
 * @param {number} [options.workerId=0] Snowflake worker id (unique per instance)
 * @param {{now(): number}} [options.clock]
 * @param {number} [options.cacheCapacity=1000]
 * @param {number} [options.storeLatencyMs=0] simulated database latency
 * @param {string} [options.baseUrl]
 * @returns {{app: UrlShortener, store: CachedStore, db: SlowStore, analytics: ClickAnalytics}}
 */
export function buildApp({ workerId = 0, clock = systemClock, cacheCapacity = 1000, storeLatencyMs = 0, baseUrl } = {}) {
  const db = new SlowStore({ latencyMs: storeLatencyMs });
  const store = new CachedStore(db, { capacity: cacheCapacity });
  const analytics = new ClickAnalytics({ clock });
  const ids = new SnowflakeGenerator({ workerId, clock });
  const metrics = new Registry();
  const app = new UrlShortener({ store, ids, analytics, clock, baseUrl, metrics });
  const lookups = metrics.counter('cache_lookups_total', 'Read-cache lookups by result.');
  metrics.onCollect(() => {
    lookups.sync({ result: 'hit' }, store.hits);
    lookups.sync({ result: 'miss' }, store.misses);
  });
  return { app, store, db, analytics };
}

/**
 * Builds the scaled service.
 * @param {object} [options]
 * @param {{now(): number}} [options.clock]
 * @param {string} [options.instanceId='i0'] unique per app server (event ids, KGS audit)
 * @param {ShardedStore} [options.db] share one to run several instances against one database
 * @param {RangeAllocator} [options.allocator] share one across instances
 * @param {ClickBroker} [options.broker] share one across instances
 * @param {ClickConsumer} [options.consumer] the stream job; share one across instances
 *   (it stands for one consumer group, which must not count an event twice)
 * @param {ClickAnalytics} [options.analytics] the shared read model
 * @param {object} [options.cache] TieredReadCache options
 * @param {false|{createPerSec: number, createBurst: number, redirectPerSec: number, redirectBurst: number}} [options.limits]
 * @param {string[]} [options.blockedDomains]
 * @param {string} [options.codeKey] secret for the Feistel code permutation
 * @param {string} [options.adminToken]
 * @param {string} [options.baseUrl]
 * @param {object} [options.logger]
 * @param {boolean} [options.trustProxy] rate limit by the last X-Forwarded-For entry; set it only behind a proxy
 * @param {number} [options.autoFlushMs=0] > 0: flush clicks and run the consumer on a timer
 * @param {object} [options.producer] ClickProducer options
 * @returns {object} app and every part, plus pump() and stop() (ships what is buffered)
 */
export function buildScaledApp({
  clock = systemClock,
  instanceId = 'i0',
  db = new ShardedStore({ shards: 8, followers: 2, replication: 'async', hot: { threshold: 500, windowMs: 1000, fanout: 2 }, clock }),
  allocator = new RangeAllocator({ rangeSize: 10_000 }),
  broker = new ClickBroker(),
  consumer = null,
  analytics = new ClickAnalytics({ clock }),
  cache = {},
  limits = { createPerSec: 1, createBurst: 20, redirectPerSec: 100, redirectBurst: 200 },
  blockedDomains = ['malware.example', 'phish.example'],
  codeKey = DEV_CODE_KEY,
  adminToken = null,
  baseUrl,
  logger = silentLogger,
  trustProxy = false,
  autoFlushMs = 0,
  producer: producerOptions = {},
} = {}) {
  const metrics = new Registry();
  const store = new TieredReadCache(db, { clock, ...cache });
  const ids = new RangeIdSource({ allocator, serverId: instanceId });
  const codes = rangeCodes(ids, new FeistelCodec({ key: codeKey }));
  const producer = new ClickProducer({ broker, clock, instanceId, ...producerOptions });
  consumer ??= new ClickConsumer({ broker, analytics });
  const blocklist = new DomainBlocklist(blockedDomains);
  const rateLimits = limits
    ? {
        create: new RateLimiter({ ratePerSec: limits.createPerSec, burst: limits.createBurst, clock }),
        redirect: new RateLimiter({ ratePerSec: limits.redirectPerSec, burst: limits.redirectBurst, clock }),
      }
    : {};
  const app = new UrlShortener({ store, codes, analytics, clicks: producer, clock, baseUrl, limits: rateLimits, blocklist, adminToken, metrics, logger, trustProxy });

  const lookups = metrics.counter('cache_lookups_total', 'Read-cache lookups by result.');
  const nodeReads = metrics.counter('db_node_reads_total', 'Reads served by each database node.');
  const fallbacks = metrics.counter('db_primary_fallbacks_total', 'Follower said not found, so the primary was asked.');
  const lag = metrics.gauge('db_replication_lag_ops', 'Writes not yet applied on followers.');
  const cacheSize = metrics.gauge('cache_entries', 'Entries in the read cache, by kind.');
  const clickEvents = metrics.counter('click_events_total', 'Click events by pipeline stage.');
  const buffered = metrics.gauge('click_buffer_events', 'Click events waiting in this instance to be sent.');
  const consumerLag = metrics.gauge('click_consumer_lag_events', 'Click events in the log not yet processed.');
  const ranges = metrics.counter('kgs_ranges_fetched_total', 'ID ranges this instance fetched from the key generation service.');
  metrics.onCollect(() => {
    const s = store.stats();
    lookups.sync({ result: 'hit' }, s.hits);
    lookups.sync({ result: 'negative_hit' }, s.negativeHits);
    lookups.sync({ result: 'miss' }, s.misses);
    lookups.sync({ result: 'coalesced' }, s.coalesced);
    cacheSize.set({ kind: 'positive' }, s.size);
    cacheSize.set({ kind: 'negative' }, s.negativeSize);
    for (const [node, n] of db.nodeReads) nodeReads.sync({ node }, n);
    fallbacks.sync({}, db.primaryFallbacks);
    lag.set({}, db.lag());
    const p = producer.stats();
    clickEvents.sync({ stage: 'sent' }, p.sent);
    clickEvents.sync({ stage: 'dropped' }, p.dropped);
    clickEvents.sync({ stage: 'send_error' }, p.sendErrors);
    clickEvents.sync({ stage: 'processed' }, consumer.processed);
    clickEvents.sync({ stage: 'duplicate' }, consumer.duplicates);
    clickEvents.sync({ stage: 'process_error' }, consumer.errors);
    buffered.set({}, p.buffered);
    consumerLag.set({}, consumer.lag());
    ranges.sync({}, ids.rangesFetched);
  });

  /** Ships buffered clicks and lets the stream job catch up (a timer does this in the running server). */
  const pump = () => {
    producer.flush();
    while (consumer.poll() > 0); // one poll reads 10,000 events at most
    broker.trim(consumer.offset); // the one consumer group is done with them
  };
  let timer = null;
  if (autoFlushMs > 0) {
    timer = setInterval(pump, autoFlushMs);
    timer.unref();
  }
  const stop = () => {
    if (timer) clearInterval(timer);
    pump();
  };
  return { app, store, db, ids, codes, analytics, producer, consumer, broker, blocklist, limits: rateLimits, metrics, pump, stop };
}

/**
 * Starts the scaled service with its settings from environment variables.
 * An empty variable counts as not set.
 * @param {Object<string, string|undefined>} [env] PORT, INSTANCE_ID, BASE_URL, ADMIN_TOKEN, CODE_KEY, TRUST_PROXY
 * @param {{sink?: (line: string) => void, graceMs?: number}} [options] sink: where log lines go (default: stdout)
 * @returns {object} every part of buildScaledApp, plus `server` and `shutdown()`
 */
export function serve(env = process.env, { sink, graceMs = SHUTDOWN_GRACE_MS } = {}) {
  const port = Number(env.PORT || DEFAULT_PORT);
  const instanceId = env.INSTANCE_ID || 'i0';
  const logger = createLogger({ sink, base: { service: 'url-shortener', instance: instanceId } });
  if (!env.CODE_KEY) logger.warn('CODE_KEY is not set: using the public development key, so short codes can be guessed');
  const parts = buildScaledApp({
    instanceId,
    baseUrl: env.BASE_URL || `http://localhost:${port}`,
    adminToken: env.ADMIN_TOKEN || null,
    codeKey: env.CODE_KEY || undefined,
    trustProxy: ['1', 'true'].includes(env.TRUST_PROXY),
    logger,
    autoFlushMs: 1000,
  });
  const server = createServer(parts.app);
  server.listen(port, () => logger.info('listening', { port: server.address().port }));
  /** Finishes open requests, then ships the clicks that are still in memory. */
  const shutdown = async () => {
    const closed = new Promise((resolve) => server.close(resolve));
    const impatient = setTimeout(() => server.closeAllConnections(), graceMs);
    await closed;
    clearTimeout(impatient);
    parts.stop();
    logger.info('stopped', { clicksNotSent: parts.producer.stats().buffered });
  };
  return { ...parts, server, shutdown };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { shutdown } = serve();
  // Without this, a deploy would throw away up to a second of clicks.
  for (const signal of ['SIGTERM', 'SIGINT']) process.once(signal, () => shutdown().then(() => process.exit(0)));
}
