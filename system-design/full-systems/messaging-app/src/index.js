/**
 * Starts the messenger server in one process on real timers: directory
 * (key server), conversations and sequencer, sharded inboxes, gateways
 * with the connection registry, push wake-ups (logged, not sent), media
 * blob store, presence, and the HTTP API.
 *
 *   PORT=18147 node src/index.js
 *   curl -s localhost:18147/health
 *
 * Environment: PORT, HOST, GATEWAYS, INBOX_SHARDS, ADMIN_TOKEN (unset or
 * empty: the public `dev-admin-token`, for this machine only), LOG (1
 * prints every log line: requests with ids, counts and timings, never a
 * body).
 * @module index
 *
 * Author: Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { realClock, secureBytes } from './clock.js';
import { createHandler, PUBLIC_ADMIN_TOKEN } from './http.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { attachServer, createMetrics } from './observability.js';
import { MessengerServer } from './service.js';

export { SimClock, mulberry32, realClock, seededBytes, secureBytes } from './clock.js';
export { Device, TrustError } from './device.js';
export { MessengerServer, dmId } from './service.js';
export { HttpTransport, LocalTransport } from './transport.js';
export { Registry, percentile } from './metrics.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {number} [o.gateways]
 * @param {number} [o.inboxShards]
 * @param {string} [o.adminToken]
 * @param {(line: string) => void|null} [o.logSink] where log lines go (null: nowhere)
 * @param {object} [o.serverOptions] anything else for MessengerServer
 */
export async function startServer({ port = 0, host = '127.0.0.1', gateways = 4, inboxShards = 4, adminToken = PUBLIC_ADMIN_TOKEN, logSink = null, serverOptions = {} } = {}) {
  const registry = new Registry();
  const metrics = createMetrics(registry);
  const logger = logSink ? createLogger({ sink: logSink, base: { service: 'messenger' } }) : silentLogger;
  const server = new MessengerServer({ clock: realClock, rand: secureBytes, gateways, inboxShards, logger, ...serverOptions });
  attachServer(registry, metrics, server);
  const expiry = setInterval(() => server.expire(), 60_000);
  expiry.unref();
  const { handler, sessions } = createHandler({ server, registry, metrics, logger, adminToken });
  const httpServer = http.createServer(handler);
  httpServer.keepAliveTimeout = 65_000;
  httpServer.requestTimeout = 0; // long polls
  await new Promise((resolve, reject) => {
    httpServer.once('error', reject);
    httpServer.listen(port, host, resolve);
  });
  const url = `http://${host}:${httpServer.address().port}`;
  return {
    url, httpServer, server, registry, metrics, logger,
    close: async () => {
      clearInterval(expiry);
      sessions.closeAll();
      const closed = new Promise((resolve) => httpServer.close(resolve));
      httpServer.closeAllConnections?.();
      await closed;
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const out = (line) => process.stdout.write(line + '\n');
  const app = await startServer({
    port: Number(process.env.PORT ?? 18147), host: process.env.HOST ?? '127.0.0.1', gateways: Number(process.env.GATEWAYS ?? 4),
    inboxShards: Number(process.env.INBOX_SHARDS ?? 4), adminToken: process.env.ADMIN_TOKEN || PUBLIC_ADMIN_TOKEN, logSink: process.env.LOG === '1' ? out : null,
  });
  createLogger({ base: { service: 'messenger' } }).info('listening', { url: app.url, gateways: app.server.gateways.gateways.size, shards: app.server.inbox.ring.shards.length });
  const stop = async () => {
    await app.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
