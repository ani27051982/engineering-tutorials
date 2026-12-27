/**
 * Wires a small real CDN on loopback and, when run directly, starts it:
 *
 *   client -> edge PoP on PORT (2 cache servers on a hash ring, edge functions)
 *          -> shield on an ephemeral port (one regional shield)
 *          -> origin on an ephemeral port (the Origin object over HTTP)
 *
 * Every hop is real HTTP with keep-alive. One metrics registry is shared
 * by the three servers of this process, so `GET /metrics` on the edge
 * shows every tier (label `tier="edge"` or `tier="shield"`, plus
 * `origin_requests_total`). The admin API (X-Admin-Token) can purge, take
 * the origin down, slow it down, edit an object or deploy a new release.
 *
 *   PORT=18111 node src/index.js
 *   curl -si http://127.0.0.1:18111/articles/7 -H 'accept-encoding: gzip' | grep -i -E 'x-cache|age|etag'
 * @module index
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { realTimers, systemClock } from './clock.js';
import { EdgeCache } from './edge.js';
import { createEdgeFunctions, signUrl } from './edge-compute.js';
import { createFrontHandler, createOriginServer, httpUpstream, listen, stopServer } from './http.js';
import { PurgeBus } from './invalidation.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { registerCdnMetrics } from './observability.js';
import { Origin } from './origin.js';
import { Pop } from './pop.js';

export { normaliseUrl, normaliseAcceptEncoding, variantKey } from './cache-key.js';
export { buildCdn, link, REGIONS } from './cdn.js';
export { VirtualScheduler, mulberry32, realTimers } from './clock.js';
export { EdgeCache, UpstreamError } from './edge.js';
export { createEdgeFunctions, signUrl, verifySignedUrl } from './edge-compute.js';
export { classify, parseCacheControl, storability } from './http-cache.js';
export { PurgeBus } from './invalidation.js';
export { ByteLru } from './lru.js';
export { Registry, percentile } from './metrics.js';
export { Origin, SizedBody } from './origin.js';
export { HashRing, HotKeyDetector, Pop } from './pop.js';

/**
 * @param {object} [o]
 * @param {number} [o.port] edge port (0 = any)
 * @param {string} [o.host] address of the edge; shield and origin always stay on 127.0.0.1, because the shield does not check signed URLs and adds the origin's secret itself
 * @param {object} [o.logger]
 * @param {string} [o.adminToken]
 * @param {string} [o.signingSecret]
 * @param {string} [o.originAuth] secret header the CDN sends to the origin
 * @param {number} [o.edgeServers]
 * @param {number} [o.upstreamTimeoutMs] how long the edge waits for the shield
 * @param {number} [o.shieldTimeoutMs] how long the shield waits for the origin: shorter, so its stale copy or error still reaches the edge
 * @param {{now(): number}} [o.clock] wall clock for signed URLs
 * @returns {Promise<{url: string, shieldUrl: string, originUrl: string, origin: Origin, pop: Pop, shield: EdgeCache, registry: Registry, functions: object, purge: Function, sign: Function, close: () => Promise<void>}>}
 */
export async function startStack({
  port = 0, host = '127.0.0.1', logger = silentLogger, adminToken = 'dev-admin-token', signingSecret = 'dev-signing-secret',
  originAuth = 'dev-origin-auth', edgeServers = 2, upstreamTimeoutMs = 5_000, shieldTimeoutMs = 0.6 * upstreamTimeoutMs, clock = systemClock,
} = {}) {
  const registry = new Registry();
  const origin = new Origin({ timers: realTimers, materialise: true, authToken: originAuth });
  const originServer = createOriginServer(origin);
  const originUrl = await listen(originServer);
  const toOrigin = httpUpstream(originUrl);

  const shield = new EdgeCache({ name: 'shield-1', tier: 'shield', pop: 'shield-1', upstream: toOrigin, upstreamTimeoutMs: shieldTimeoutMs, upstreamHeaders: { 'x-cdn-auth': originAuth }, maxBytes: 256e6 });
  let pop = null;
  const nodes = () => [...(pop ? pop.servers.values() : []), shield];
  const metrics = registerCdnMetrics(registry, { nodes, origin, pops: () => (pop ? [pop] : []) });
  const shieldServer = http.createServer(createFrontHandler({ handle: (req) => shield.handle(req), registry, metrics, tier: 'shield', logger, health: () => ({ node: shield.name, ...shield.usage() }) }));
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  shieldServer.keepAliveTimeout = 65_000;
  const shieldUrl = await listen(shieldServer);
  const toShield = httpUpstream(shieldUrl);

  const functions = createEdgeFunctions({ secret: signingSecret, clock });
  pop = new Pop({
    id: 'edge-1', region: 'local', timers: realTimers, servers: edgeServers,
    makeServer: (id) => new EdgeCache({
      name: id, tier: 'edge', pop: 'edge-1', upstream: toShield, fallbackUpstream: toOrigin, upstreamTimeoutMs,
      upstreamHeaders: { 'x-cdn-auth': originAuth }, functions, maxBytes: 64e6,
    }),
  });
  const bus = new PurgeBus({ timers: realTimers, delayMs: () => 0 });
  const purge = (what) => bus.purge({ shields: [shield], pops: [pop] }, { host: what.host, ...what });
  const sign = (path, ttlSec) => signUrl(path, Math.floor(clock.now() / 1000) + ttlSec, signingSecret);

  const admin = {
    // {"url": "/articles/7"} or {"tag": "article-7"}, optional "soft": true; "host" defaults to the edge's.
    purge: async (body) => {
      if (typeof body.url !== 'string' && typeof body.tag !== 'string') return { status: 400, body: { error: 'give "url" or "tag"' } };
      const r = await purge({ host: body.host ?? edgeHost, url: body.url, tag: body.tag, soft: body.soft === true });
      return { removed: r.removed, ms: Math.round(r.completedAt - r.issuedAt), deliveries: r.deliveries.map((d) => ({ id: d.id, tier: d.tier, removed: d.removed })) };
    },
    // {"down": "503" | "refuse" | false, "delayMs": 0, "bump": "/articles/7", "deploy": "r2"}
    origin: (body) => {
      if ('down' in body) origin.down = body.down === '503' || body.down === 'refuse' ? body.down : false;
      if ('delayMs' in body) {
        const ms = Number(body.delayMs) || 0;
        origin.serviceMs = () => ms;
      }
      const out = { down: origin.down, release: origin.release };
      if (typeof body.bump === 'string') out.version = origin.bump(body.bump);
      if (typeof body.deploy === 'string' && /^[a-z0-9]{1,16}$/.test(body.deploy)) out.asset = origin.deploy(body.deploy);
      return out;
    },
    // GET /_cdn/sign?path=/private/report-7.pdf&ttl=60 (demo only: in production the app signs)
    sign: (_body, url) => {
      const path = url.searchParams.get('path') ?? '';
      const ttl = Number(url.searchParams.get('ttl') ?? 60);
      if (!/^\/private\/[a-z0-9-]+\.pdf$/.test(path) || !(Number.isInteger(ttl) && ttl >= 1 && ttl <= 86400)) return { status: 400, body: { error: 'path /private/<name>.pdf and a whole ttl 1..86400' } };
      return { url: sign(path, ttl) };
    },
  };
  const edgeServer = http.createServer(createFrontHandler({
    handle: (req) => pop.handle(req), registry, metrics, tier: 'edge', logger, admin, adminToken,
    health: () => ({ pop: pop.id, servers: [...pop.ring.nodes], shield: shieldUrl, origin: { up: !origin.down, release: origin.release } }),
  }));
  edgeServer.keepAliveTimeout = 65_000; // see http.js
  const url = await listen(edgeServer, port, host);
  const edgeHost = new URL(url).host;
  return {
    url, shieldUrl, originUrl, origin, pop, shield, registry, functions, purge, sign, nodes,
    close: async () => {
      await stopServer(edgeServer);
      toShield.close();
      await stopServer(shieldServer);
      toOrigin.close();
      await stopServer(originServer);
    },
  };
}

/**
 * What `npm start` reads from the environment. An empty value counts as not
 * set: an empty secret would sign links that anybody can make.
 * @param {Record<string, string|undefined>} env
 */
export function optionsFromEnv(env) {
  return {
    port: Number(env.PORT || 18111), host: env.HOST || undefined, adminToken: env.CDN_ADMIN_TOKEN || undefined,
    signingSecret: env.CDN_SIGNING_SECRET || undefined, originAuth: env.CDN_ORIGIN_AUTH || undefined,
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const logger = createLogger({ base: { service: 'cdn-edge-cache' } });
  const stack = await startStack({ ...optionsFromEnv(process.env), logger });
  logger.info('listening', { edge: stack.url, shield: stack.shieldUrl, origin: stack.originUrl, adminToken: process.env.CDN_ADMIN_TOKEN ? '(from CDN_ADMIN_TOKEN)' : 'dev-admin-token' });
  const stop = async () => {
    await stack.close();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
}
