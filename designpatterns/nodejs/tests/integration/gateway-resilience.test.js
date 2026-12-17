// Integration 1: API gateway -> retry -> circuit breaker -> flaky backend.
//
// The breaker opens after repeated failures and the gateway answers 503
// without touching the backend; after the reset timeout a successful trial
// call closes the breaker again.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiGateway } from '../../microservices/apigateway/api-gateway.js';
import { CircuitBreaker, CircuitOpenError, CircuitState } from '../../microservices/circuitbreaker/circuit-breaker.js';
import { RetryPolicy } from '../../microservices/retry/retry.js';

function buildStack() {
  let now = 0;
  const backend = {
    healthy: false,
    calls: 0,
    async handle(req) {
      this.calls += 1;
      if (!this.healthy) throw new Error('inventory backend down');
      return { status: 200, body: `stock for ${req.path}` };
    },
  };
  const breaker = new CircuitBreaker({ failureThreshold: 3, resetTimeoutMs: 1000, now: () => now });
  const delays = [];
  const retryPolicy = new RetryPolicy({
    maxAttempts: 2,
    baseDelayMs: 50,
    multiplier: 2,
    maxDelayMs: 500,
    sleep: async (ms) => void delays.push(ms),
    // Retrying a call the breaker refused is pointless: it would be refused again.
    shouldRetry: (err) => !(err instanceof CircuitOpenError),
  });
  const gateway = new ApiGateway()
    .route('/inventory', 'inventory-service')
    .register('inventory-service', (req) => retryPolicy.execute(() => breaker.call(() => backend.handle(req))));
  return { gateway, backend, breaker, delays, advance: (ms) => (now += ms) };
}

test('breaker opens under failure, gateway answers 503, then recovers', async () => {
  const { gateway, backend, breaker, delays, advance } = buildStack();

  // Request 1: two attempts, two failures -> 502 from the exhausted retry.
  assert.equal((await gateway.handle({ path: '/inventory/sku-1' })).status, 502);
  assert.equal(backend.calls, 2);
  assert.equal(breaker.state, CircuitState.CLOSED);

  // Request 2: third failure trips the breaker; the retry is refused -> 503.
  assert.equal((await gateway.handle({ path: '/inventory/sku-1' })).status, 503);
  assert.equal(backend.calls, 3);
  assert.equal(breaker.state, CircuitState.OPEN);

  // Request 3: fails fast, the backend is not called and nothing is retried.
  const fastFail = await gateway.handle({ path: '/inventory/sku-1' });
  assert.equal(fastFail.status, 503);
  assert.equal(backend.calls, 3);
  assert.deepEqual(delays, [50, 50], 'one backoff per request that actually retried');

  // After the reset timeout the backend has recovered: the trial call succeeds.
  advance(1000);
  backend.healthy = true;
  const ok = await gateway.handle({ path: '/inventory/sku-1' });
  assert.equal(ok.status, 200);
  assert.equal(ok.body, 'stock for /inventory/sku-1');
  assert.equal(breaker.state, CircuitState.CLOSED);
  assert.ok(ok.headers['x-request-id']);
});

test('a transient failure is absorbed by the retry and never reaches the client', async () => {
  const { gateway, backend, breaker } = buildStack();
  backend.healthy = true;
  const original = backend.handle.bind(backend);
  let first = true;
  backend.handle = async (req) => {
    if (first) {
      first = false;
      backend.calls += 1;
      throw new Error('blip');
    }
    return original(req);
  };
  assert.equal((await gateway.handle({ path: '/inventory/x' })).status, 200);
  assert.equal(breaker.failureCount, 0, 'the later success reset the count');
});
