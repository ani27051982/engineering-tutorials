/**
 * Unit tests for metrics, structured logs, runScreen's metrics, and a
 * small run of the load simulation (deterministic, BFF beats the
 * alternatives where it should).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createLogger, requestIdFrom } from '../../src/log.js';
import { Registry, percentile } from '../../src/metrics.js';
import { MobileBff } from '../../src/mobile-bff.js';
import { bffMetrics, collectBffGauges, runScreen } from '../../src/observability.js';
import { CONFIGS, WORKLOAD, plan, simulate } from '../../src/simulation.js';
import { world } from '../helpers.js';

describe('metrics and logs', () => {
  it('renders counters and histograms in Prometheus text and computes percentiles', () => {
    const r = new Registry();
    r.counter('x_total', 'X.').inc({ a: 'b' }, 2);
    const h = r.histogram('lat_seconds', 'L.', { buckets: [0.1, 1] });
    for (const v of [0.05, 0.5, 2]) h.observe({}, v);
    const text = r.render();
    assert.match(text, /# TYPE x_total counter\nx_total\{a="b"\} 2\n/);
    assert.match(text, /lat_seconds_bucket\{le="0.1"\} 1\nlat_seconds_bucket\{le="1"\} 2\nlat_seconds_bucket\{le="\+Inf"\} 3\n/);
    assert.equal(percentile([5, 1, 3], 50), 3);
    assert.deepEqual(h.summary(), { count: 3, p50: 0.5, p95: 2, p99: 2 });
  });

  it('keeps a well-formed request id and replaces a hostile one', () => {
    assert.equal(requestIdFrom('abc-123'), 'abc-123');
    assert.equal(requestIdFrom('a b\n"x"', () => 'new'), 'new');
    const lines = [];
    createLogger({ sink: (l) => lines.push(l), clock: { now: () => 0 } }).child({ requestId: 'r1' }).info('request', { route: 'web_product' });
    assert.deepEqual(JSON.parse(lines[0]), { ts: '1970-01-01T00:00:00.000Z', level: 'info', msg: 'request', requestId: 'r1', route: 'web_product' });
  });

  it('runScreen records screens by result, latency, size and dropped sections; gauges per downstream', async () => {
    const w = world({ latency: { catalog: 10, pricing: 5, reviews: 12, recommendations: 2000 } });
    const registry = new Registry();
    const m = bffMetrics(registry);
    const bff = new MobileBff({ transport: w.transport, timers: w.timers, metrics: m });
    collectBffGauges(registry, m, [bff]);
    await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p0042', userId: 'ana' }, metrics: m, screen: 'mobile_v2_product' }));
    const text = registry.render();
    assert.match(text, /bff_screens_total\{bff="mobile",result="partial",screen="mobile_v2_product"\} 1/);
    assert.match(text, /bff_partial_sections_total\{bff="mobile",section="similar"\} 1/);
    assert.match(text, /bff_screen_duration_seconds_count\{bff="mobile",screen="mobile_v2_product"\} 1/);
    assert.match(text, /bff_downstream_calls_total\{bff="mobile",downstream="recommendations",op="similar",result="deadline"\} 1/);
    assert.match(text, /bff_circuit_state\{bff="mobile",downstream="catalog"\} 0/);
    assert.match(text, /bff_cache_entries\{bff="mobile",downstream="pricing"\} 1/);
    await w.timers.settle(() => runScreen({ bff, method: 'product', query: { id: 'p9999', userId: 'ana' }, metrics: m, screen: 'mobile_v2_product' }));
    assert.match(registry.render(), /bff_screens_total\{bff="mobile",result="client_error",screen="mobile_v2_product"\} 1/);
  });
});

describe('load simulation (small workload)', () => {
  const small = { ...WORKLOAD, durationSec: 3, screensPerSec: { mobile: 30, web: 20 } };

  it('plans the same screens for every run', () => {
    assert.deepEqual(plan(small), plan(small));
    assert.ok(plan(small).length > 100);
  });

  it('a direct screen that fails counts the calls it made, so the table adds up', async () => {
    const faulty = { ...small, services: { ...small.services, pricing: { ...small.services.pricing, failRate: 0.2 } } };
    const r = await simulate(CONFIGS[0], faulty);
    assert.ok(r.rows.every((x) => x.errorPct > 5));
    for (const x of r.rows) assert.equal(x.roundTripsPerScreen, x.downstreamCallsPerScreen, 'one call is one round trip');
    const sent = Object.values(r.downstream).reduce((t, d) => t + d.calls, 0);
    const counted = r.rows.reduce((t, x) => t + x.downstreamCallsPerScreen * x.screens, 0);
    assert.ok(Math.abs(sent - counted) < 2, `sent ${sent}, rows add up to ${counted}`); // the rows are rounded
  });

  it('is deterministic and shows the BFF trade-offs', async () => {
    const results = {};
    for (const c of CONFIGS) results[c.name] = await simulate(c, small);
    assert.deepEqual(await simulate(CONFIGS[3], small), results.bff, 'same seed, same numbers');
    const row = (cfg, client) => results[cfg].rows.find((r) => r.client === client);
    // One round trip and far fewer bytes than the alternatives for the phone.
    assert.equal(row('bff', 'mobile').roundTripsPerScreen, 1);
    assert.ok(row('direct', 'mobile').roundTripsPerScreen > 5);
    assert.ok(row('bff', 'mobile').bytesPerScreen * 5 < row('gateway', 'mobile').bytesPerScreen);
    // Batching and caches cut downstream calls by an order of magnitude.
    assert.ok(row('bff', 'web').downstreamCallsPerScreen * 5 < row('bff-naive', 'web').downstreamCallsPerScreen);
    // The slow recommendations service: partial screens instead of slow or failed ones.
    assert.ok(row('bff', 'mobile').p99Ms < row('gateway', 'mobile').p99Ms);
    assert.equal(row('bff', 'mobile').errorPct, 0);
    assert.ok(row('gateway', 'mobile').errorPct > 0);
  });
});
