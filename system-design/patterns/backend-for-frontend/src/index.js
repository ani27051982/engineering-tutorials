/**
 * Wires the pieces together and, when run directly, starts everything on
 * ONE port: the mobile BFF, the web BFF, the generic gateway, and the four
 * fake downstream services mounted under /svc/<name>/ (the BFFs reach them
 * over real HTTP on loopback, through pooled keep-alive sockets).
 *
 *   PORT=18108 node src/index.js
 *   curl -s localhost:18108/mobile/v2/home -H 'X-User-Id: ana'
 *   curl -s localhost:18108/web/products/p0042
 *   curl -s -XPOST localhost:18108/svc/recommendations/_chaos -H 'content-type: application/json' -d '{"delayMs":600}'
 *   curl -si localhost:18108/mobile/v2/products/p0042 | grep -i x-partial
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { FULL } from './client.js';
import { realTimers } from './clock.js';
import { makeData } from './data.js';
import { createDownstreamHandler } from './downstream-http.js';
import { GATEWAY, GenericGateway } from './gateway.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { MOBILE, MobileBff, scaleTimeouts } from './mobile-bff.js';
import { bffMetrics, collectBffGauges } from './observability.js';
import { createHandler, stopServer } from './service.js';
import { SERVICES, createServices } from './services.js';
import { DISPLAY_LIB_VERSION } from './shared/display.js';
import { HttpTransport } from './transport.js';
import { WEB, WebBff } from './web-bff.js';

export { FULL, NAIVE, ServiceClient, createClients } from './client.js';
export { VirtualScheduler, mulberry32, realTimers } from './clock.js';
export { CONTRACTS, checkContract } from './contracts.js';
export { RequestContext } from './context.js';
export { DirectClient } from './direct.js';
export { createDownstreamServer } from './downstream-http.js';
export { BffError, DownstreamError } from './errors.js';
export { GenericGateway } from './gateway.js';
export { Registry, percentile } from './metrics.js';
export { MOBILE, MobileBff, scaleTimeouts } from './mobile-bff.js';
export { CircuitBreaker, ConcurrencyLimiter, RetryBudget, Singleflight, TtlCache, withDeadline } from './resilience.js';
export { HashRing, HotKeyDetector, InstancePool } from './scaling.js';
export { createServer, stopServer } from './service.js';
export { OPS, createServices } from './services.js';
export { HttpTransport, LocalTransport } from './transport.js';
export { WEB, WebBff } from './web-bff.js';

/**
 * Builds the BFF side (two BFFs and the gateway) over one transport.
 * @param {{transport: object, timers?: object, options?: object, registry?: Registry, rand?: () => number, timeoutScale?: number}} o
 */
export function buildBffs({ transport, timers = realTimers, options = FULL, registry = new Registry(), rand = Math.random, timeoutScale = 1 }) {
  const metrics = bffMetrics(registry);
  const bffs = {
    mobile: new MobileBff({ transport, timers, options, metrics, rand, config: scaleTimeouts(MOBILE, timeoutScale) }),
    web: new WebBff({ transport, timers, options, metrics, rand, config: scaleTimeouts(WEB, timeoutScale) }),
    gateway: new GenericGateway({ transport, timers, metrics, config: scaleTimeouts(GATEWAY, timeoutScale) }),
  };
  collectBffGauges(registry, metrics, Object.values(bffs));
  return { bffs, metrics, registry };
}

/**
 * Starts the whole stack on one HTTP server.
 * @param {object} [o]
 * @param {number} [o.port=0]
 * @param {string} [o.host='127.0.0.1']
 * @param {Record<string, string>|null} [o.downstreamUrls] use these services instead of mounting fakes
 * @param {object} [o.options] FULL or NAIVE
 * @param {object} [o.logger]
 * @param {{maxSockets?: number}} [o.pool] keep-alive pool per downstream
 * @param {number} [o.timeoutScale=1] multiplies every deadline and budget (load runs on busy machines)
 * @returns {Promise<{server: http.Server, url: string, bffs: object, transport: HttpTransport, registry: Registry, downstreams: object, close: () => Promise<void>}>}
 */
export async function startStack({ port = 0, host = '127.0.0.1', downstreamUrls = null, options = FULL, logger = silentLogger, pool = { maxSockets: 32 }, timeoutScale = 1 } = {}) {
  const downstreams = {};
  if (!downstreamUrls) {
    const services = createServices(makeData());
    for (const name of SERVICES) downstreams[name] = createDownstreamHandler(services[name]);
  }
  let handler = (req, res) => {
    res.writeHead(503);
    res.end();
  };
  const server = http.createServer((req, res) => handler(req, res));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  const url = `http://${host}:${server.address().port}`;
  const urls = downstreamUrls ?? Object.fromEntries(SERVICES.map((s) => [s, `${url}/svc/${s}`]));
  const transport = new HttpTransport(urls, pool);
  const { bffs, metrics, registry } = buildBffs({ transport, options, timeoutScale });
  const pools = registry.gauge('bff_pool_sockets', 'Keep-alive sockets per downstream, by state (active, idle).');
  const opened = registry.counter('bff_pool_connections_opened_total', 'TCP connections opened per downstream (low = sockets reused).');
  registry.onCollect(() => {
    for (const [downstream, s] of Object.entries(transport.poolStats())) {
      pools.set({ downstream, state: 'active' }, s.sockets);
      pools.set({ downstream, state: 'idle' }, s.free);
      opened.sync({ downstream }, s.opened);
    }
  });
  handler = createHandler({
    bffs, registry, metrics, downstreams, logger,
    health: () => ({ bffs: Object.keys(bffs), downstreams: Object.keys(urls), displayLib: DISPLAY_LIB_VERSION, pools: transport.poolStats() }),
  });
  return {
    server, url, bffs, transport, registry, downstreams,
    close: async () => {
      transport.close();
      await stopServer(server);
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PORT ?? 18108);
  const logger = createLogger({ base: { service: 'backend-for-frontend' } });
  const stack = await startStack({ port, host: process.env.HOST ?? '127.0.0.1', logger });
  logger.info('listening', { url: stack.url, bffs: ['mobile', 'web', 'gateway'], downstreams: '/svc/<name>/' });
  const stop = async () => {
    await stack.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
