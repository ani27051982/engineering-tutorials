/**
 * Wires the pieces together and, when run directly, starts the server.
 *
 *   PORT=8080 WORKER_ID=1 node src/index.js
 *   curl -s -XPOST localhost:8080/shorten -H 'content-type: application/json' -d '{"url":"https://example.com"}'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { ClickAnalytics } from './analytics.js';
import { systemClock } from './clock.js';
import { UrlShortener, createServer } from './service.js';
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

/**
 * Builds a fully wired service with in-memory storage.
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
  const app = new UrlShortener({ store, ids, analytics, clock, baseUrl });
  return { app, store, db, analytics };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 8080);
  const { app } = buildApp({ workerId: Number(process.env.WORKER_ID ?? 0), baseUrl: process.env.BASE_URL ?? `http://localhost:${port}` });
  createServer(app).listen(port, () => console.log(`url-shortener listening on :${port}`));
}
