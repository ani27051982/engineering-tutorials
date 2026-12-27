/**
 * Wires the service and, when run directly, starts it:
 *
 *   HTTP -> QueryCache -> Database (table with indexes)
 *              ^               |
 *              +- ChangeFeed <-+
 *
 *   PORT=18151 STRATEGY=ranges node src/index.js
 *   curl -si 'localhost:18151/products?category=shoes&limit=3'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import { fileURLToPath } from 'node:url';
import { realTimers } from './clock.js';
import { Database } from './database.js';
import { ChangeFeed } from './feed.js';
import { createServer } from './http.js';
import { jsonLogger } from './log.js';
import { Metrics, publishCacheMetrics } from './metrics.js';
import { QueryCache } from './query-cache.js';
import { STRATEGIES } from './strategies.js';
import { shopTable } from './workload.js';

/**
 * Starts the service on loopback.
 * @param {object} [o]
 * @param {number} [o.port=0] 0 picks a free port
 * @param {string} [o.strategy='ranges'] a key of STRATEGIES
 * @param {string} [o.adminToken]
 * @param {(line: string) => void} [o.write] where log lines go; nowhere by default
 * @param {object} [o.shop] options of `seedCatalogue`
 * @param {object} [o.cache] options of QueryCache
 * @param {object} [o.database] options of Database
 * @param {number} [o.feedDelayMs=5]
 * @returns {Promise<{url: string, table: object, db: Database, cache: QueryCache, feed: ChangeFeed, close: () => Promise<void>}>}
 */
export async function startServer({
  port = 0, strategy = 'ranges', adminToken = 'dev-admin-token', write = () => {}, shop = {}, cache: cacheOptions = {}, database = {}, feedDelayMs = 5,
} = {}) {
  // `ADMIN_TOKEN=` in a shell script or a compose file sets it to nothing, and then an empty header would be enough.
  if (adminToken === '') throw new Error('ADMIN_TOKEN must not be empty; leave it unset for the development token');
  if (!Object.hasOwn(STRATEGIES, strategy)) throw new Error(`STRATEGY must be one of ${Object.keys(STRATEGIES).join(', ')}`);
  const timers = realTimers;
  const table = shopTable({ now: timers.now, ...shop });
  const db = new Database({ table, timers, ...database });
  const cache = new QueryCache({ db, strategy: STRATEGIES[strategy](), timers, maxStaleMs: 250, rebuildEveryMs: 100, ...cacheOptions });
  const feed = new ChangeFeed({ table, timers, deliver: (c) => cache.apply(c), delayMs: feedDelayMs });
  const metrics = new Metrics();
  publishCacheMetrics(metrics, { cache, db });
  const log = jsonLogger(write);
  const server = createServer({ cache, db, feed, metrics, log, adminToken });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, '127.0.0.1', resolve);
  });
  const url = `http://127.0.0.1:${server.address().port}`;
  log('listening', { url, strategy });
  const close = () => new Promise((resolve) => {
    server.close(() => resolve());
    server.closeAllConnections();
  });
  return { url, table, db, cache, feed, close };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const service = await startServer({
    port: Number(process.env.PORT ?? 18151), strategy: process.env.STRATEGY, adminToken: process.env.ADMIN_TOKEN,
    write: (line) => process.stdout.write(`${line}\n`),
  });
  for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => service.close());
}
