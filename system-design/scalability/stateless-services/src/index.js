/**
 * Starts the shop on one port: an in-process fleet of instances behind a
 * round-robin balancer (see http.js), the session store, the object store,
 * and a graceful shutdown on SIGTERM.
 *
 *   MODE=stateless PORT=18132 node src/index.js
 *   curl -s -X POST localhost:18132/login -H 'content-type: application/json' -d '{"user":"ann"}'
 *
 * Environment: PORT, HOST, MODE (stateful, stateless, tokens), INSTANCES,
 * PAYMENT_MS, PRESTOP_MS, DRAIN_TIMEOUT_MS, RATE_LIMIT (per IP per 10 s),
 * REPLICA_LAG_MS (how far the store's replicas trail; 300 makes the
 * read-your-writes anomaly easy to see with curl),
 * CRON_MS (reminder tick on every instance; 0 = off), ADMIN_TOKEN,
 * TRUST_FORWARDED_FOR=1 (behind one trusted proxy: take the client IP from
 * the last entry of X-Forwarded-For), LOG=1 (print every request as a JSON
 * line). An empty variable counts as unset. All configuration comes from the
 * environment (a twelve-factor style habit), so the same build runs
 * anywhere.
 *
 * SIGTERM (what an orchestrator sends before it kills a pod):
 *   1. readiness goes false: GET /ready answers 503, so the balancer stops
 *      sending new requests at its next checks; requests that still
 *      arrive are served, and every response says `Connection: close`;
 *   2. after PRESTOP_MS the listener closes (no new connections);
 *   3. in-flight requests finish (at most DRAIN_TIMEOUT_MS), idle
 *      keep-alive connections are closed, the process exits 0.
 * A second SIGTERM or SIGINT during the drain exits at once.
 * @module index
 *
 * Author: Animesh Kumar Dubey
 */

import http from 'node:http';
import { fileURLToPath } from 'node:url';
import { createHandler, Gateway } from './http.js';
import { createLogger, silentLogger } from './log.js';
import { Registry } from './metrics.js';
import { attachGateway, createMetrics } from './observability.js';

export { Gateway } from './http.js';
export { ShopInstance, PRESETS, STATEFUL, STATELESS, STATELESS_TOKENS } from './app.js';
export { Registry, percentile } from './metrics.js';

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * @param {object} [o]
 * @param {number} [o.port] 0 = any free port
 * @param {string} [o.host]
 * @param {'stateful'|'stateless'|'tokens'} [o.mode]
 * @param {number} [o.instances]
 * @param {number} [o.paymentMs]
 * @param {number} [o.preStopMs] process drain: serve this long after readiness goes false
 * @param {number} [o.drainTimeoutMs]
 * @param {number} [o.instancePreStopMs] per-instance drain inside the process (scale-in)
 * @param {number} [o.hcIntervalMs]
 * @param {object} [o.config] shared config, e.g. {rateLimit: 1000}
 * @param {number} [o.replicaLagMs] replication lag of the store
 * @param {object} [o.options] instance option overrides
 * @param {number} [o.cronMs] 0 = no timer
 * @param {string} [o.adminToken]
 * @param {boolean} [o.trustForwardedFor]
 * @param {((line: string) => void)|null} [o.logSink] request logs (null: none)
 * @param {((line: string) => void)|null} [o.lifecycleSink] drain and scaling logs (default: logSink)
 */
export async function startServer({
  port = 0, host = '127.0.0.1', mode = 'stateless', instances = 4, paymentMs = 50, preStopMs = 2000, drainTimeoutMs = 10_000,
  instancePreStopMs = 300, hcIntervalMs = 100, config = {}, replicaLagMs = 0, options = {}, cronMs = 0, adminToken = 'dev-admin-token',
  trustForwardedFor = false, logSink = null, lifecycleSink = logSink,
} = {}) {
  const logger = logSink ? createLogger({ sink: logSink, base: { service: 'shop', mode } }) : silentLogger;
  const life = lifecycleSink ? createLogger({ sink: lifecycleSink, base: { service: 'shop', mode } }) : silentLogger;
  const registry = new Registry();
  const metrics = createMetrics(registry);
  const gateway = new Gateway({ mode, options, instances, paymentMs, hcIntervalMs, preStopMs: instancePreStopMs, drainTimeoutMs, config, replicaLagMs, logger: life });
  attachGateway(registry, metrics, gateway);
  const lifecycle = { draining: false };
  let inflight = 0;
  let idle = null;
  const handler = createHandler({ gateway, registry, metrics, logger, adminToken, trustForwardedFor, lifecycle });
  const server = http.createServer((req, res) => {
    inflight++;
    res.on('close', () => {
      inflight--;
      if (inflight === 0 && idle) idle();
    });
    handler(req, res);
  });
  // Longer than the 60 s of a usual balancer: whoever closes first can close just as a request arrives, and it is lost.
  server.keepAliveTimeout = 65_000;
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(port, host, resolve);
  });
  const url = `http://${host}:${server.address().port}`;
  let cron = null;
  if (cronMs > 0) {
    cron = setInterval(() => gateway.cronTick(Math.floor(Date.now() / cronMs)), cronMs);
    cron.unref();
  }

  let drained = null;
  /** The SIGTERM sequence; resolves when the process may exit. */
  const drain = () => {
    if (drained) return drained;
    drained = (async () => {
      lifecycle.draining = true;
      life.info('sigterm: readiness false, still serving', { inflight, preStopMs });
      await sleep(preStopMs);
      const closed = new Promise((resolve) => server.close(resolve));
      life.info('stopped accepting connections', { inflight });
      if (inflight > 0) await Promise.race([new Promise((resolve) => { idle = resolve; }), sleep(drainTimeoutMs)]);
      const cut = inflight;
      server.closeIdleConnections?.();
      server.closeAllConnections?.();
      await closed;
      if (cron) clearInterval(cron);
      await gateway.close();
      life.info('drained, exiting', { cutInFlight: cut });
      return { cutInFlight: cut };
    })();
    return drained;
  };

  return {
    url, server, gateway, registry, metrics, lifecycle, drain,
    get inflight() {
      return inflight;
    },
    /** Immediate stop (tests). */
    close: async () => {
      lifecycle.draining = true;
      const closed = new Promise((resolve) => server.close(resolve));
      server.closeAllConnections?.();
      await closed;
      if (cron) clearInterval(cron);
      await gateway.close();
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const env = process.env;
  const num = (name, dflt) => {
    const v = env[name] === undefined || env[name] === '' ? dflt : Number(env[name]);
    if (!Number.isFinite(v) || v < 0) throw new RangeError(`${name} must be a number >= 0`);
    return v;
  };
  const out = (line) => process.stdout.write(line + '\n');
  const mode = env.MODE || 'stateless';
  const app = await startServer({
    port: num('PORT', 18132), host: env.HOST || '127.0.0.1', mode, instances: num('INSTANCES', 4), paymentMs: num('PAYMENT_MS', 50),
    preStopMs: num('PRESTOP_MS', 2000), drainTimeoutMs: num('DRAIN_TIMEOUT_MS', 10_000), cronMs: num('CRON_MS', 0),
    config: { rateLimit: num('RATE_LIMIT', 20) }, replicaLagMs: num('REPLICA_LAG_MS', 0), adminToken: env.ADMIN_TOKEN || 'dev-admin-token',
    trustForwardedFor: env.TRUST_FORWARDED_FOR === '1', logSink: env.LOG === '1' ? out : null, lifecycleSink: out,
  });
  const log = createLogger({ base: { service: 'shop', mode } });
  let stopping = false;
  const onSignal = async (sig) => {
    if (stopping) process.exit(1); // second signal: give up on the drain
    stopping = true;
    log.info('signal', { signal: sig });
    if (sig === 'SIGINT') {
      await app.close();
      process.exit(0);
    }
    const r = await app.drain();
    log.info('exit', { code: 0, cutInFlight: r.cutInFlight });
    process.exit(0);
  };
  process.on('SIGTERM', () => onSignal('SIGTERM'));
  process.on('SIGINT', () => onSignal('SIGINT'));
  // Announce readiness only once the signal handlers are in place: a
  // SIGTERM that arrives right after this line is always drained.
  log.info('listening', { url: app.url, instances: app.gateway.members.length, options: app.gateway.options, adminToken: env.ADMIN_TOKEN ? '(from ADMIN_TOKEN)' : 'dev-admin-token' });
}
