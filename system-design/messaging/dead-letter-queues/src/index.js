/**
 * Starts the pipeline in one process on real timers: the `orders` topic
 * (in memory), the processor, the retry tiers, the parking lot, the DLQ,
 * the redrive tooling, both breakers, the fake fulfilment service and the
 * HTTP API.
 *
 *   PORT=18129 node src/index.js
 *   curl -s -X POST localhost:18129/orders -H 'content-type: application/json' \
 *     -d '{"orderId":"ord-1","type":"OrderCreated","seq":1,"warehouse":"w-1","items":[{"sku":"sku-1","quantity":2}]}'
 *
 * Environment: PORT, HOST, PARTITIONS, ADMIN_TOKEN (empty counts as unset), TIER_SCALE (0.01 makes
 * the 5s / 1m / 10m tiers wait 50 ms / 600 ms / 6 s, for playing with it),
 * LOG (1 prints every log line: requests, retries, dead letters, breakers).
 * @module index
 *
 * Author: Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { mulberry32, realClock } from './clock.js';
import { createHandler } from './http.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { attachPipeline, createMetrics } from './observability.js';
import { createPipeline, DEFAULT_TIERS } from './pipeline.js';

export { Broker, ConsumerGroup, hashKey, partitionFor } from './broker.js';
export { mulberry32, realClock, SimClock } from './clock.js';
export { DeadLetterQueue } from './dlq.js';
export { classify, stackHash } from './errors.js';
export { createPipeline, DEFAULT_TIERS } from './pipeline.js';
export { RedriveJob, startRedrive } from './redrive.js';
export { Registry, percentile } from './metrics.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {number} [o.partitions]
 * @param {{name: string, delayMs: number}[]} [o.tiers]
 * @param {number} [o.tierScale] multiplies every tier delay (names stay)
 * @param {string} [o.adminToken]
 * @param {number} [o.expireEveryMs] how often DLQ entries past the retention are expired
 * @param {object} [o.downstreamOptions]
 * @param {object} [o.pipelineOptions] anything else for createPipeline
 * @param {(line: string) => void|null} [o.logSink] where log lines go (null: nowhere)
 * @returns {Promise<{url: string, server: http.Server, pipeline: object, registry: Registry, metrics: object, close: () => Promise<void>}>}
 */
export async function startServer({
  port = 0, host = '127.0.0.1', partitions = 8, tiers = DEFAULT_TIERS, tierScale = 1, adminToken = 'dev-admin-token', expireEveryMs = 60_000,
  downstreamOptions = {}, pipelineOptions = {}, logSink = null,
} = {}) {
  const registry = new Registry();
  const metrics = createMetrics(registry);
  const logger = logSink ? createLogger({ sink: logSink, base: { service: 'order-processor' } }) : silentLogger;
  const pipeline = createPipeline({
    clock: realClock, rand: mulberry32(1), logger, partitions,
    tiers: tiers.map((t) => ({ name: t.name, delayMs: t.delayMs * tierScale })),
    timeoutMs: 500,
    downstreamOptions: { baseMs: 1, meanExtraMs: 1, capMs: 20, ...downstreamOptions },
    dlq: { maxEntries: 100_000 },
    storm: { pause: true, cooldownMs: 30_000 },
    downstreamBreaker: {},
    ...pipelineOptions,
  });
  attachPipeline(registry, metrics, pipeline);
  pipeline.start();
  const requestLogger = logSink ? createLogger({ sink: logSink, base: { service: 'http' } }) : silentLogger;
  const server = http.createServer(createHandler({ pipeline, registry, metrics, logger: requestLogger, adminToken }));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  const sweeper = setInterval(() => pipeline.dlq.expire(), expireEveryMs);
  const url = `http://${host}:${server.address().port}`;
  return {
    url, server, pipeline, registry, metrics,
    close: async () => {
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections?.();
      await closed;
      clearInterval(sweeper);
      pipeline.stop();
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = (line) => process.stdout.write(line + '\n');
  const tierScale = Number(process.env.TIER_SCALE ?? 1);
  if (!(tierScale > 0 && tierScale <= 1)) throw new RangeError('TIER_SCALE must be in (0, 1]');
  const app = await startServer({
    port: Number(process.env.PORT ?? 18129), host: process.env.HOST ?? '127.0.0.1', partitions: Number(process.env.PARTITIONS ?? 8),
    adminToken: process.env.ADMIN_TOKEN || 'dev-admin-token', tierScale, logSink: process.env.LOG === '1' ? out : null,
  });
  createLogger({ base: { service: 'dead-letter-queues' } }).info('listening', {
    url: app.url, partitions: app.pipeline.partitions, tiers: app.pipeline.tiers.map((t) => `${t.name}=${t.delayMs}ms`),
    adminToken: process.env.ADMIN_TOKEN ? '(from ADMIN_TOKEN)' : 'dev-admin-token',
  });
  const stop = async () => {
    await app.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
