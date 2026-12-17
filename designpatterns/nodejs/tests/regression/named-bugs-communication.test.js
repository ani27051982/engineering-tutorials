// Regression: named tests for bugs in the communication patterns (service
// discovery, API composition, backend for frontend, pub/sub). Each test name
// says which bug it guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ServiceRegistry, DiscoveryClient, UnknownInstanceError } from '../../microservices/servicediscovery/service-discovery.js';
import { ApiComposer } from '../../microservices/apicomposition/api-composition.js';
import { CatalogService, MobileBff } from '../../microservices/backendforfrontend/backend-for-frontend.js';
import { PubSubBroker } from '../../microservices/pubsub/pubsub.js';

test('bug: a raw round-robin index went out of range after an instance expired', () => {
  let now = 0;
  const registry = new ServiceRegistry({ ttlMs: 1000, now: () => now });
  const client = new DiscoveryClient(registry);
  for (const i of [0, 1, 2]) registry.register('orders', `o-${i}`, `addr-${i}`);
  client.nextInstance('orders');
  client.nextInstance('orders');
  now = 500;
  registry.heartbeat('orders', 'o-0');
  now = 1000; // o-1 and o-2 expire
  assert.equal(client.nextInstance('orders').address, 'addr-0');
});

test('bug: a heartbeat revived an instance that had already expired', () => {
  let now = 0;
  const registry = new ServiceRegistry({ ttlMs: 100, now: () => now });
  registry.register('users', 'u-1', 'a');
  now = 100;
  assert.throws(() => registry.heartbeat('users', 'u-1'), UnknownInstanceError);
});

test('bug: a synchronous throw in one part stopped the composer from calling later parts', async () => {
  const called = [];
  const { values } = await new ApiComposer()
    .addPart('a', false, () => {
      called.push('a');
      throw new Error('a down');
    })
    .addPart('b', true, () => {
      called.push('b');
      return 2;
    })
    .compose();
  assert.deepEqual([...values.entries()], [['b', 2]]);
  assert.deepEqual(called, ['a', 'b']);
});

test('bug: a full last mobile page pointed to an empty next page', () => {
  const products = [0, 1, 2, 3].map((i) => ({ id: `p${i}`, name: 'n', description: 'd', priceCents: 1, imageUrl: 'u', category: 'c', stock: 1, weightGrams: 1 }));
  assert.equal(new MobileBff(new CatalogService(products), { pageSize: 2 }).productList(2).nextPage, null);
});

test('bug: an ack in one subscription removed the other subscription\'s copy', () => {
  const broker = new PubSubBroker({ visibilityTimeoutMs: 1000, now: () => 0 });
  broker.subscribe('a', 't');
  broker.subscribe('b', 't');
  broker.publish('t', 'x');
  broker.poll('a', 1);
  broker.ack('a', 'm1');
  assert.deepEqual(broker.poll('b', 1).map((m) => m.attempt), [1]);
});

test('bug: a prefix test let "orders.*" match "orders.created.eu"', () => {
  const broker = new PubSubBroker({ visibilityTimeoutMs: 1000, now: () => 0 });
  broker.subscribe('s', 'orders.*');
  broker.publish('orders.created.eu', 'x');
  assert.deepEqual(broker.poll('s', 10), []);
});
