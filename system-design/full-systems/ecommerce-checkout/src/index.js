/**
 * Starts the shop's HTTP API on one port, with the background jobs
 * (reservation expiry, stuck-saga recovery, abandoned carts) on real
 * timers.
 *
 *   PORT=18145 node src/index.js
 *   curl -s -X POST localhost:18145/cart/items -H 'x-user-id: ann' -H 'content-type: application/json' -d '{"sku":"sku-tee","qty":2}'
 *
 * Environment: PORT, HOST, ADMIN_TOKEN, RESERVATION_TTL_MS (default 15
 * minutes), INDEX_LAG_MS (how long the "my orders" index trails the
 * orders; 500 makes the read-your-writes fix easy to see with curl),
 * SHIP_DELAY_MS (ship and capture automatically after this; default: only
 * on POST /admin/ship), LOG=1 (one JSON line per request).
 * @module index
 *
 * Author: Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { createHandler, createRealShop } from './http.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { attachShop, createMetrics } from './observability.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {object} [o.options] shop options (see shop.js SAFE)
 * @param {object} [o.latency] shop latencies
 * @param {string} [o.adminToken]
 * @param {((line: string) => void)|null} [o.logSink] request logs (null: none)
 * @param {number} [o.backgroundMs] how often the sweepers run
 */
export async function startServer({ port = 0, host = '127.0.0.1', options = {}, latency = {}, adminToken = 'dev-admin-token', logSink = null, backgroundMs = 1000 } = {}) {
  const logger = logSink ? createLogger({ sink: logSink, base: { service: 'checkout' } }) : silentLogger;
  const shop = createRealShop({ options, latency, logger });
  const registry = new Registry();
  const metrics = createMetrics(registry, shop);
  attachShop(registry, metrics, shop);
  const handler = createHandler({ shop, registry, metrics, logger, adminToken });
  const server = http.createServer(handler);
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  shop.startBackground(backgroundMs);
  return {
    url: `http://${host}:${server.address().port}`, server, shop, registry,
    close: async () => {
      shop.stopBackground();
      shop.relay.pause();
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections?.();
      await closed;
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const env = process.env;
  const num = (name, dflt) => {
    const v = env[name] === undefined || env[name] === '' ? dflt : Number(env[name]);
    if (Number.isNaN(v) || v < 0) throw new RangeError(`${name} must be a number >= 0`);
    return v;
  };
  const out = (line) => process.stdout.write(line + '\n');
  const app = await startServer({
    port: num('PORT', 18145), host: env.HOST || '127.0.0.1', adminToken: env.ADMIN_TOKEN || 'dev-admin-token', // an empty variable is an unset one
    options: { reservationTtlMs: num('RESERVATION_TTL_MS', 15 * 60_000), shipDelayMs: num('SHIP_DELAY_MS', Infinity) },
    latency: { relayDelayMs: num('INDEX_LAG_MS', 20) },
    logSink: env.LOG === '1' ? out : null,
  });
  const log = createLogger({ base: { service: 'checkout' } });
  const stop = async (sig) => {
    log.info('signal', { signal: sig });
    await app.close();
    process.exit(0);
  };
  process.on('SIGTERM', () => stop('SIGTERM'));
  process.on('SIGINT', () => stop('SIGINT'));
  log.info('listening', { url: app.url, adminToken: env.ADMIN_TOKEN ? '(from ADMIN_TOKEN)' : 'dev-admin-token' });
}
