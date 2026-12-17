// Integration: API gateway -> strangler router -> circuit breaker -> new service.
//
// The gateway fronts the strangler router. The migrated route's new service
// is called through a circuit breaker. When the new service fails, the
// breaker opens and the gateway answers 503 without calling it; the operator
// rolls the route back to the legacy system (200 again), and once the new
// service is healthy the route is migrated again and a half-open trial closes
// the breaker.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiGateway } from '../../microservices/apigateway/api-gateway.js';
import { CircuitBreaker, CircuitState } from '../../microservices/circuitbreaker/circuit-breaker.js';
import { StranglerRouter } from '../../microservices/stranglerfig/strangler-router.js';

test('breaker trips and the route is rolled back to legacy', async () => {
  let now = 0;
  const service = {
    healthy: true,
    calls: 0,
    handle(request) {
      this.calls += 1;
      if (!this.healthy) throw new Error('orders-v2 unreachable');
      return { status: 200, body: `new ${request.path}` };
    },
  };
  const breaker = new CircuitBreaker({ failureThreshold: 2, resetTimeoutMs: 1000, now: () => now });
  const router = new StranglerRouter(
    ({ path }) => ({ status: 200, body: `legacy ${path}` }),
    (request) => breaker.call(() => service.handle(request)),
  );
  const gateway = new ApiGateway().route('/', 'shop').register('shop', (request) => router.handle(request));
  const get = () => gateway.handle({ path: '/orders/1' });
  router.migrate('/orders');

  assert.equal((await get()).body, 'new /orders/1');

  service.healthy = false;
  assert.equal((await get()).status, 502);
  assert.equal((await get()).status, 502);
  assert.equal(breaker.state, CircuitState.OPEN);
  const calls = service.calls;
  assert.equal((await get()).status, 503, 'fail fast');
  assert.equal(service.calls, calls, 'the open breaker did not call the service');

  router.rollback('/orders');
  const legacy = await get();
  assert.deepEqual([legacy.status, legacy.body], [200, 'legacy /orders/1']);
  assert.match(legacy.headers['x-request-id'], /^req-\d+$/);

  service.healthy = true;
  now += 1000;
  router.migrate('/orders');
  assert.equal((await get()).body, 'new /orders/1');
  assert.equal(breaker.state, CircuitState.CLOSED);
});
