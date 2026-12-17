/**
 * The metrics of a BFF process, and `runScreen`, the one place a screen is
 * executed and measured (the HTTP server and the load simulation both use
 * it, so the simulation's numbers and /metrics mean the same thing).
 *
 * Per BFF (label `bff`: mobile, web, gateway) and per downstream (label
 * `downstream`): calls by result, latency, where each key came from
 * (request cache, shared cache, coalesced, fetched), refusals by the
 * limiter and the breaker, retries, contract violations, in-flight calls,
 * breaker state and cache size. Labels are fixed sets: never a product id
 * or a user id, so the number of time series stays bounded.
 * @module observability
 *
 * @author Animesh Kumar Dubey
 */

import { BffError } from './errors.js';

/** Buckets in seconds for screens and downstream calls (1 ms to 5 s). */
export const LATENCY_BUCKETS = [0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.15, 0.25, 0.5, 0.8, 1, 2.5, 5];
/** Buckets in bytes for response sizes. */
export const SIZE_BUCKETS = [256, 1024, 2048, 4096, 8192, 16_384, 32_768, 65_536, 131_072];

/**
 * Registers the BFF metrics on a registry.
 * @param {import('./metrics.js').Registry} registry
 * @returns {object}
 */
export function bffMetrics(registry) {
  return {
    screens: registry.counter('bff_screens_total', 'Screens served, by bff, screen and result (complete, partial, client_error, error).'),
    screenLatency: registry.histogram('bff_screen_duration_seconds', 'Server-side time to build a screen, by bff and screen.', { buckets: LATENCY_BUCKETS }),
    bytes: registry.histogram('bff_response_bytes', 'Response body size, by bff and screen.', { buckets: SIZE_BUCKETS }),
    partial: registry.counter('bff_partial_sections_total', 'Optional sections dropped from a screen, by bff and section.'),
    calls: registry.counter('bff_downstream_calls_total', 'Calls to downstream services, by bff, downstream, op and result.'),
    latency: registry.histogram('bff_downstream_duration_seconds', 'Downstream call latency seen by the BFF, by bff and downstream.', { buckets: LATENCY_BUCKETS }),
    keys: registry.counter('bff_downstream_keys_total', 'Keys requested, by where the answer came from (request_cache, shared_cache, coalesced, fetched).'),
    rejected: registry.counter('bff_downstream_rejected_total', 'Calls refused before they left, by reason (limit, circuit_open).'),
    retries: registry.counter('bff_retries_total', 'Retry decisions, by result (retried, no_time, budget_exhausted).'),
    contract: registry.counter('bff_contract_violations_total', 'Answers that broke the consumer contract, by downstream and op.'),
    inflight: registry.gauge('bff_downstream_inflight', 'Calls in flight now, by bff and downstream.'),
    breaker: registry.gauge('bff_circuit_state', 'Circuit breaker state: 0 closed, 1 half open, 2 open.'),
    cacheEntries: registry.gauge('bff_cache_entries', 'Entries in the shared cache, by bff and downstream.'),
  };
}

const BREAKER = { closed: 0, half_open: 1, open: 2 };

/**
 * Copies live state (in-flight calls, breaker state, cache size) of the
 * given BFF instances into gauges at scrape time.
 * @param {import('./metrics.js').Registry} registry
 * @param {object} m from bffMetrics
 * @param {Array<{name: string, clients: object}>} bffs
 */
export function collectBffGauges(registry, m, bffs) {
  registry.onCollect(() => {
    for (const bff of bffs) {
      for (const [downstream, c] of Object.entries(bff.clients)) {
        const labels = { bff: bff.name, downstream };
        m.inflight.set(labels, c.inFlight);
        m.breaker.set(labels, c.breaker ? BREAKER[c.breaker.state] : 0);
        m.cacheEntries.set(labels, c.cache.size);
      }
    }
  });
}

/**
 * Runs one screen of one BFF and records it.
 * @param {object} o
 * @param {{name: string, timers: object, context: Function}} o.bff
 * @param {string} o.method the BFF method (home, product, products, ...)
 * @param {object} o.query its arguments
 * @param {object} [o.req] requestId, minVersions, log
 * @param {object} [o.metrics] from bffMetrics
 * @param {string} [o.screen] label (defaults to the method)
 * @returns {Promise<{status: number, body: object, text: string, ms: number, partial: string[], ctx: object}>}
 */
export async function runScreen({ bff, method, query, req = {}, metrics = null, screen = method }) {
  const ctx = bff.context(req);
  const started = bff.timers.now();
  let status = 200;
  let body;
  try {
    body = await bff[method](ctx, query);
  } catch (err) {
    if (err instanceof BffError) {
      status = err.status;
      body = { error: err.message, code: err.code };
    } else {
      status = 500;
      body = { error: 'internal error' };
      ctx.log.error('unhandled error', { error: String(err?.stack ?? err) });
    }
  }
  const ms = bff.timers.now() - started;
  const text = JSON.stringify(body);
  const partial = status === 200 ? [...ctx.degraded] : [];
  if (metrics) {
    const labels = { bff: bff.name, screen };
    const result = status >= 500 ? 'error' : status >= 400 ? 'client_error' : partial.length > 0 ? 'partial' : 'complete';
    metrics.screens.inc({ ...labels, result });
    metrics.screenLatency.observe(labels, ms / 1000);
    metrics.bytes.observe(labels, Buffer.byteLength(text));
    for (const section of partial) metrics.partial.inc({ bff: bff.name, section });
  }
  return { status, body, text, ms, partial, ctx };
}
