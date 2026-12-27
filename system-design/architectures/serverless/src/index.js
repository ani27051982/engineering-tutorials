/**
 * Starts the serverless app in one process: the platform with the shop's
 * functions on real timers, the database behind a proxy, the async
 * invoker, the payments queue and its poller, the workflow engine, and
 * the HTTP front door.
 *
 *   PORT=18124 node src/index.js
 *   curl -s localhost:18124/api/products/p-0042 -D - -o /dev/null | grep -i x-cold-start
 *
 * Environment: PORT, HOST, ACCOUNT_LIMIT, DB_MODE (proxy | direct),
 * DB_MAX_CONNECTIONS, PROXY_CONNECTIONS, CHARGE_MODE (naive | eventual |
 * store | store+key), ADMIN_TOKEN, LOG (1 to print every JSON log line).
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { createApp } from './app.js';
import { realClock } from './clock.js';
import { createHandler } from './http.js';
import { createLogger, LogStore, teeSink } from './log.js';
import { Registry } from './metrics.js';
import { attachApp, createMetrics } from './observability.js';

export { createApp } from './app.js';
export { AsyncInvoker, DeadLetterQueue, backoffMs } from './async.js';
export { mulberry32, realClock, SimClock } from './clock.js';
export { ConnectionProxy, Database, DirectPools } from './db.js';
export { IdempotencyStore, PaymentProvider, chargeOne } from './idempotency.js';
export { Registry, percentile } from './metrics.js';
export { Orchestrator } from './orchestrator.js';
export { cpuFactor, OUTCOME, Platform } from './platform.js';
export { assignLanes, EventSourceMapping, MessageQueue } from './queue.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {string} [o.adminToken]
 * @param {(line: string) => void|null} [o.logSink] extra sink for every log line (stdout with LOG=1)
 * @param {object} [o.appOptions] createApp options (accountLimit, dbMode, chargeMode, payments, ...)
 * @returns {Promise<{url: string, server: http.Server, app: object, registry: Registry, metrics: object, logStore: LogStore, close: () => Promise<void>}>}
 */
export async function startServer({ port = 0, host = '127.0.0.1', adminToken = 'dev-admin-token', logSink = null, appOptions = {} } = {}) {
  const registry = new Registry();
  const metrics = createMetrics(registry);
  const logStore = new LogStore({ max: 200_000 });
  const sink = logSink ? teeSink(logStore.sink, logSink) : logStore.sink;
  const logger = createLogger({ sink, base: { service: 'faas' } });
  const app = createApp({ clock: realClock, profile: 'real', logger, onReport: metrics.onReport, makeId: () => randomUUID(), ...appOptions });
  attachApp(registry, metrics, app);
  const server = http.createServer(createHandler({ app, registry, metrics, logStore, logger: createLogger({ sink, base: { service: 'gateway' } }), adminToken }));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  const url = `http://${host}:${server.address().port}`;
  return {
    url, server, app, registry, metrics, logStore,
    close: async () => {
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections?.();
      await closed;
      app.stop();
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = (line) => process.stdout.write(line + '\n');
  const env = process.env;
  const appOptions = {
    accountLimit: Number(env.ACCOUNT_LIMIT ?? 1000), dbMode: env.DB_MODE ?? 'proxy', dbMaxConnections: Number(env.DB_MAX_CONNECTIONS ?? 100),
    proxyConnections: Number(env.PROXY_CONNECTIONS ?? 20), chargeMode: env.CHARGE_MODE ?? 'store+key',
  };
  const s = await startServer({ port: Number(env.PORT ?? 18124), host: env.HOST ?? '127.0.0.1', adminToken: env.ADMIN_TOKEN || 'dev-admin-token', logSink: env.LOG === '1' ? out : null, appOptions });
  createLogger({ base: { service: 'faas' } }).info('listening', { url: s.url, functions: [...s.app.platform.fns.keys()], ...appOptions, adminToken: env.ADMIN_TOKEN ? '(from ADMIN_TOKEN)' : 'dev-admin-token' });
  const stop = async () => {
    await s.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
