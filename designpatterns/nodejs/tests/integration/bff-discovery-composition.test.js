// Integration: gateway -> mobile BFF -> service discovery + API composition -> pub/sub.
//
// The mobile BFF answers GET /mobile/orders/<id> for the user in x-user-id.
// It finds an instance of each downstream service through the
// DiscoveryClient (round robin), composes the response with the
// OrderDetailsComposer and publishes "order.viewed", which an analytics
// subscription on "order.*" polls and acknowledges. The last test sends one
// composed request over real HTTP on 127.0.0.1 (http.request, so proxy
// settings can never intercept the loopback call).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { ApiGateway, createHttpServer, REQUEST_ID_HEADER } from '../../microservices/apigateway/api-gateway.js';
import { ServiceRegistry, DiscoveryClient } from '../../microservices/servicediscovery/service-discovery.js';
import { OrderDetailsComposer, CompositionError } from '../../microservices/apicomposition/api-composition.js';
import { CatalogService, MobileBff } from '../../microservices/backendforfrontend/backend-for-frontend.js';
import { PubSubBroker } from '../../microservices/pubsub/pubsub.js';

const FULL_BODY = 'order=o-1 user=Ada total_cents=3250 items=3 recommendations=lamp,desk errors=';

function buildSystem() {
  const clock = { t: 0 };
  const now = () => clock.t;
  const registry = new ServiceRegistry({ ttlMs: 10_000, now });
  /** Stands in for the network: address -> host, plus calls per address. */
  const hosts = new Map();
  const calls = new Map();
  const userHost = { getUser: async (id) => ({ id, name: { 'u-1': 'Ada' }[id] }) };
  for (const [service, id, address, host] of [
    ['users', 'users-a', '10.0.1.1:80', userHost],
    ['users', 'users-b', '10.0.1.2:80', userHost],
    ['orders', 'orders-a', '10.0.2.1:80', {
      getOrder: async (orderId) => {
        if (orderId !== 'o-1') throw new Error(`no order ${orderId}`);
        return { id: 'o-1', userId: 'u-1', items: [{ sku: 'book', quantity: 2, unitPriceCents: 1500 }, { sku: 'pen', quantity: 1, unitPriceCents: 250 }] };
      },
    }],
    ['recommendations', 'recs-a', '10.0.3.1:80', { recommend: async () => ['lamp', 'desk'] }],
  ]) {
    registry.register(service, id, address);
    hosts.set(address, host);
  }
  const discovery = new DiscoveryClient(registry);
  // Each downstream proxy looks up a fresh instance per call, then "sends" the request to it.
  const via = (service) => {
    const address = discovery.nextInstance(service).address;
    calls.set(address, (calls.get(address) ?? 0) + 1);
    return hosts.get(address);
  };
  const composer = new OrderDetailsComposer(
    { getUser: (id) => via('users').getUser(id) },
    { getOrder: (id) => via('orders').getOrder(id) },
    { recommend: (id) => via('recommendations').recommend(id) },
  );
  const broker = new PubSubBroker({ visibilityTimeoutMs: 5_000, now });
  broker.subscribe('analytics', 'order.*');
  const mobile = new MobileBff(new CatalogService([
    { id: 'p1', name: 'Trail Shoe', description: 'Light', priceCents: 8999, imageUrl: 'https://img/p1.jpg', category: 'shoes', stock: 3, weightGrams: 640 },
  ]));

  async function mobileBff(req) {
    const parts = req.path.split('?')[0].split('/').filter(Boolean); // mobile, orders, <id>
    if (parts[1] === 'products') {
      return { status: 200, body: mobile.productList(1).items.map((c) => `${c.id}:${c.thumbnailUrl}`).join(',') };
    }
    const userId = req.headers['x-user-id'] ?? '';
    let d;
    try {
      d = await composer.getOrderDetails(userId, parts[2]);
    } catch (err) {
      if (err instanceof CompositionError) return { status: 502, body: `cannot build order details: ${err.part}` };
      throw err;
    }
    broker.publish('order.viewed', `${d.orderId}:${userId}`);
    const recs = d.recommendations === null ? '-' : d.recommendations.join(',');
    return {
      status: 200,
      body: `order=${d.orderId} user=${d.userName} total_cents=${d.totalCents} items=${d.itemCount} recommendations=${recs} errors=${d.errors.join(',')}`,
    };
  }

  const gateway = new ApiGateway().route('/mobile', 'mobile-bff').register('mobile-bff', mobileBff);
  const get = (path) => gateway.handle({ path, headers: { 'x-user-id': 'u-1' } });
  return { clock, registry, calls, broker, gateway, get };
}

test('composed order details through the gateway', async () => {
  const res = await buildSystem().get('/mobile/orders/o-1');
  assert.equal(res.status, 200);
  assert.equal(res.body, FULL_BODY);
  assert.equal(res.headers[REQUEST_ID_HEADER], 'req-1');
});

test('discovery spreads user calls over both instances', async () => {
  const s = buildSystem();
  await s.get('/mobile/orders/o-1');
  await s.get('/mobile/orders/o-1');
  assert.equal(s.calls.get('10.0.1.1:80'), 1);
  assert.equal(s.calls.get('10.0.1.2:80'), 1);
  assert.equal(s.calls.get('10.0.2.1:80'), 2);
});

test('the order.viewed event reaches analytics once and is acknowledged', async () => {
  const s = buildSystem();
  await s.get('/mobile/orders/o-1');
  const [message, ...rest] = s.broker.poll('analytics', 10);
  assert.deepEqual(rest, []);
  assert.deepEqual([message.topic, message.payload], ['order.viewed', 'o-1:u-1']);
  assert.equal(s.broker.ack('analytics', message.id), true);
  assert.equal(s.broker.pendingCount('analytics'), 0);
});

test('an expired recommendations instance gives a partial response', async () => {
  const s = buildSystem();
  s.clock.t = 6_000;
  s.registry.heartbeat('users', 'users-a');
  s.registry.heartbeat('users', 'users-b');
  s.registry.heartbeat('orders', 'orders-a');
  s.clock.t = 10_000; // recs-a missed its heartbeat and expired
  const res = await s.get('/mobile/orders/o-1');
  assert.equal(res.status, 200);
  assert.ok(res.body.endsWith('recommendations=- errors=recommendations'), res.body);
});

test('a missing order is a bad gateway and publishes nothing', async () => {
  const s = buildSystem();
  const res = await s.get('/mobile/orders/o-404');
  assert.deepEqual([res.status, res.body], [502, 'cannot build order details: order']);
  assert.equal(s.broker.pendingCount('analytics'), 0);
});

test('the mobile product list is served by the same BFF', async () => {
  assert.equal((await buildSystem().get('/mobile/products')).body, 'p1:https://img/p1.jpg?w=200');
});

test('one composed request over real HTTP', async () => {
  const s = buildSystem();
  const server = createHttpServer(s.gateway);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  try {
    const { port } = server.address();
    const res = await new Promise((resolve, reject) => {
      const req = http.request(
        { host: '127.0.0.1', port, method: 'GET', path: '/mobile/orders/o-1', headers: { 'x-user-id': 'u-1' }, agent: false },
        (response) => {
          let body = '';
          response.setEncoding('utf8');
          response.on('data', (chunk) => (body += chunk));
          response.on('end', () => resolve({ status: response.statusCode, headers: response.headers, body }));
        },
      );
      req.on('error', reject);
      req.end();
    });
    assert.equal(res.status, 200);
    assert.equal(res.body, FULL_BODY);
    assert.equal(res.headers[REQUEST_ID_HEADER], 'req-1');
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
  assert.equal(s.broker.poll('analytics', 10)[0].payload, 'o-1:u-1');
});
