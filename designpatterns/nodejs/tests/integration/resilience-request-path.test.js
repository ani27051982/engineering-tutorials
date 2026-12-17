// Integration: rate limiter -> bulkhead -> timeout -> fallback on one request path.
//
// A product page endpoint: the rate limiter answers 429 before any work is
// done; the catalog call runs in the `catalog` bulkhead (two slots) under the
// request deadline with a 300 ms per-call timeout; a bulkhead rejection or a
// timeout is served by the fallback chain (last good page, else a generic
// page). A health check reports the saturated bulkhead as a non-critical DOWN
// component, so readiness is DEGRADED (still 200) while the pool is full.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RateLimiter } from '../../microservices/ratelimiter/rate-limiter.js';
import { BulkheadRegistry } from '../../microservices/bulkhead/bulkhead.js';
import { Deadline, ManualClock, SimulatedDownstream } from '../../microservices/timeout/timeout.js';
import { FallbackChain } from '../../microservices/fallback/fallback.js';
import { HealthChecker, down, up } from '../../microservices/healthcheck/health-check.js';

const REQUEST_BUDGET_MS = 1000;
const CATALOG_TIMEOUT_MS = 300;

function productPage() {
  const clock = new ManualClock();
  const backend = { latencyMs: 50, calls: [] };
  const limiter = new RateLimiter({ capacity: 3, refillPerSecond: 1, now: clock.now });
  const catalog = new BulkheadRegistry().register('catalog', 2, 0);
  let deadline;
  const pages = new FallbackChain(
    (product) => catalog.execute(() => deadline.call((t) => {
      backend.calls.push(product);
      return new SimulatedDownstream(clock, backend.latencyMs, `page:${product}`).call(t);
    }, CATALOG_TIMEOUT_MS)),
    () => 'page:generic',
  );
  const health = new HealthChecker({ now: clock.now, ttlMs: 0 });
  health.register('catalog-bulkhead', false, () => {
    const detail = `${catalog.activeCount}/${catalog.maxConcurrent} active`;
    return catalog.isSaturated ? down(`saturated: ${detail}`) : up(detail);
  });

  async function handle(apiKey, product) {
    const decision = limiter.tryAcquire(apiKey);
    if (!decision.allowed) {
      return { status: 429, headers: { 'retry-after-ms': String(decision.retryAfterMs) }, body: 'rate limited' };
    }
    deadline = new Deadline(clock.now, REQUEST_BUDGET_MS);
    const { value, source } = await pages.get(product);
    return { status: 200, headers: { 'x-source': source }, body: value };
  }
  return { clock, backend, catalog, health, handle };
}

test('the healthy path serves the primary', async () => {
  const p = productPage();
  const response = await p.handle('key-a', 'sku-1');
  assert.deepEqual([response.status, response.body, response.headers['x-source']], [200, 'page:sku-1', 'primary']);
  assert.equal(p.catalog.activeCount, 0);
  assert.equal((await p.health.readiness()).status, 'UP');
});

test('a slow catalog times out and the last good page is served', async () => {
  const p = productPage();
  await p.handle('key-a', 'sku-1');
  p.backend.latencyMs = 5000;
  const started = p.clock.now();
  const response = await p.handle('key-a', 'sku-1');
  assert.deepEqual([response.body, response.headers['x-source']], ['page:sku-1', 'cache']);
  assert.equal(p.clock.now() - started, CATALOG_TIMEOUT_MS);
  assert.equal((await p.handle('key-a', 'sku-2')).headers['x-source'], 'default');
});

test('a saturated bulkhead degrades health and falls back', async () => {
  const p = productPage();
  await p.handle('key-a', 'sku-1');
  p.catalog.acquire('in-flight-1');
  p.catalog.acquire('in-flight-2');
  const report = await p.health.readiness();
  assert.deepEqual([report.status, report.httpStatus], ['DEGRADED', 200]);
  assert.equal(report.components['catalog-bulkhead'].details, 'saturated: 2/2 active');

  const callsBefore = p.backend.calls.length;
  assert.equal((await p.handle('key-a', 'sku-1')).headers['x-source'], 'cache');
  assert.equal(p.backend.calls.length, callsBefore);
  assert.equal(p.catalog.rejectedCount, 1);

  p.catalog.release('in-flight-1');
  assert.equal((await p.health.readiness()).status, 'UP');
  assert.equal((await p.handle('key-a', 'sku-1')).headers['x-source'], 'primary');
});

test('concurrent requests really share the two catalog slots', async () => {
  const p = productPage();
  // Three requests start in the same tick; their catalog calls are pending
  // promises, so the third finds both slots taken and falls back at once.
  const responses = await Promise.all([p.handle('key-a', 'sku-1'), p.handle('key-b', 'sku-2'), p.handle('key-c', 'sku-3')]);
  assert.deepEqual(responses.map((r) => r.headers['x-source']), ['primary', 'primary', 'default']);
});

test('a rate-limited client gets 429 and never reaches the bulkhead', async () => {
  const p = productPage();
  for (let i = 0; i < 3; i += 1) assert.equal((await p.handle('key-a', 'sku-1')).status, 200);
  const callsBefore = p.backend.calls.length;
  p.clock.advance(1);
  const response = await p.handle('key-a', 'sku-1');
  assert.equal(response.status, 429);
  // Three 50 ms backend calls plus 1 ms refilled 151 of the 1000 milli-tokens needed.
  assert.equal(response.headers['retry-after-ms'], '849');
  assert.equal(p.backend.calls.length, callsBefore);
  assert.equal((await p.handle('key-b', 'sku-1')).status, 200);
});
