/**
 * Starts the whole event-driven system in one process: the bus, the
 * services (order, payment, kitchen, dispatch, notification), the order
 * view and analytics projections, one consumer group per service with real
 * timers, and the HTTP API.
 *
 *   PORT=18122 node src/index.js
 *   curl -s -X POST localhost:18122/orders -H 'content-type: application/json' \
 *     -d '{"customerId":"c-42","restaurantId":"r-7","city":"London","items":[{"sku":"pad-thai","qty":2,"price":11.5}]}'
 *
 * Environment: PORT, HOST, STYLE (state | notification), FLOW
 * (choreography | orchestration), PARTITIONS, ADMIN_TOKEN, LOG (1 to print
 * every event's log line).
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { realClock } from './clock.js';
import { createHandler } from './http.js';
import { createLogger, LogStore, silentLogger, teeSink } from './log.js';
import { Registry } from './metrics.js';
import { attachSystem, createMetrics } from './observability.js';
import { createSystem } from './system.js';

export { EventBus, ConsumerGroup, hashKey, partitionFor } from './bus.js';
export { mulberry32, realClock, SimClock } from './clock.js';
export { ConsumerInstance, TransientError, backoffMs } from './consumer.js';
export { causedBy, makeEvent, FLOW, STEP, STATUS } from './events.js';
export { IdempotencyKeys, KeyReusedError } from './idempotency.js';
export { LogStore, createLogger } from './log.js';
export { Registry, percentile } from './metrics.js';
export { AnalyticsProjection, NaiveView, OrderView } from './projections.js';
export { checkCompatibility, EventReader, SchemaRegistry, Upcasters } from './schema.js';
export { createSystem } from './system.js';
export { reconstructFlow } from './tracing.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {'state'|'notification'} [o.style]
 * @param {'choreography'|'orchestration'} [o.flow]
 * @param {number} [o.partitions]
 * @param {string} [o.adminToken]
 * @param {number} [o.ryowWaitMs]
 * @param {(line: string) => void|null} [o.logSink] extra sink for every log line (stdout in `make run`)
 * @param {number} [o.logStoreMax]
 * @param {object} [o.instances]
 * @returns {Promise<{url: string, server: http.Server, sys: object, registry: Registry, metrics: object, logStore: LogStore, close: () => Promise<void>}>}
 */
export async function startServer({
  port = 0, host = '127.0.0.1', style = 'state', flow = 'choreography', partitions = 8, adminToken = 'dev-admin-token', ryowWaitMs = 200,
  logSink = null, logStoreMax = 200_000, instances = {},
} = {}) {
  const registry = new Registry();
  const metrics = createMetrics(registry);
  const logStore = new LogStore({ max: logStoreMax });
  const eventLogger = createLogger({ sink: logSink ? teeSink(logStore.sink, logSink) : logStore.sink });
  const sys = createSystem({ clock: realClock, style, flow, partitions, instances, logger: eventLogger, onViewApplied: metrics.onViewApplied }).start();
  attachSystem(registry, metrics, sys);
  const requestLogger = logSink ? createLogger({ sink: logSink, base: { service: 'http' } }) : silentLogger;
  const server = http.createServer(createHandler({ sys, registry, metrics, logStore, logger: requestLogger, adminToken, ryowWaitMs }));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  const url = `http://${host}:${server.address().port}`;
  return {
    url, server, sys, registry, metrics, logStore,
    close: async () => {
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections?.();
      await closed;
      sys.stop();
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = (line) => process.stdout.write(line + '\n');
  const app = await startServer({
    port: Number(process.env.PORT ?? 18122), host: process.env.HOST ?? '127.0.0.1', style: process.env.STYLE ?? 'state',
    flow: process.env.FLOW ?? 'choreography', partitions: Number(process.env.PARTITIONS ?? 8), adminToken: process.env.ADMIN_TOKEN || 'dev-admin-token',
    logSink: process.env.LOG === '1' ? out : null,
  });
  createLogger({ base: { service: 'event-driven' } }).info('listening', { url: app.url, style: app.sys.style, flow: app.sys.flow, partitions: app.sys.bus.partitionCount('orders'), adminToken: process.env.ADMIN_TOKEN ? '(from ADMIN_TOKEN)' : 'dev-admin-token' });
  const stop = async () => {
    await app.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
