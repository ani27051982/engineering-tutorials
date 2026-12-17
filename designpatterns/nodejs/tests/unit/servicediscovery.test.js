// Unit tests: microservices/servicediscovery
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  ServiceRegistry,
  DiscoveryClient,
  UnknownServiceError,
  NoHealthyInstanceError,
  UnknownInstanceError,
} from '../../microservices/servicediscovery/service-discovery.js';

function setup(ttlMs = 1000) {
  const clock = { t: 0 };
  const registry = new ServiceRegistry({ ttlMs, now: () => clock.t });
  return { clock, registry, client: new DiscoveryClient(registry) };
}

const ids = (registry, service) => registry.healthyInstances(service).map((i) => i.instanceId);

test('healthy instances are sorted by instance id', () => {
  const { registry } = setup();
  registry.register('orders', 'o-2', '10.0.0.2:80');
  registry.register('orders', 'o-1', '10.0.0.1:80');
  registry.register('users', 'u-1', '10.0.1.1:80');
  assert.deepEqual(ids(registry, 'orders'), ['o-1', 'o-2']);
  assert.equal(registry.healthyInstances('orders')[0].address, '10.0.0.1:80');
});

test('an instance expires exactly at the ttl', () => {
  const { clock, registry } = setup();
  registry.register('orders', 'o-1', 'a');
  clock.t = 999;
  assert.deepEqual(ids(registry, 'orders'), ['o-1']);
  clock.t = 1000;
  assert.throws(() => registry.healthyInstances('orders'), NoHealthyInstanceError);
});

test('heartbeats extend the lease', () => {
  const { clock, registry } = setup();
  registry.register('orders', 'o-1', 'a');
  for (let i = 1; i <= 5; i++) {
    clock.t = i * 900;
    registry.heartbeat('orders', 'o-1');
  }
  assert.equal(registry.healthyInstances('orders')[0].lastHeartbeatMs, 4500);
});

test('heartbeat for an unknown or expired instance fails and removes it', () => {
  const { clock, registry } = setup();
  assert.throws(() => registry.heartbeat('orders', 'ghost'), UnknownInstanceError);
  registry.register('orders', 'o-1', 'a');
  clock.t = 1000;
  assert.throws(() => registry.heartbeat('orders', 'o-1'), /expired/);
  assert.throws(() => registry.healthyInstances('orders'), UnknownServiceError);
});

test('re-registering replaces the address and refreshes the lease', () => {
  const { clock, registry } = setup();
  registry.register('orders', 'o-1', 'old');
  clock.t = 800;
  registry.register('orders', 'o-1', 'new');
  clock.t = 1600;
  assert.equal(registry.healthyInstances('orders')[0].address, 'new');
});

test('deregister is idempotent', () => {
  const { registry } = setup();
  registry.register('orders', 'o-1', 'a');
  assert.equal(registry.deregister('orders', 'o-1'), true);
  assert.equal(registry.deregister('orders', 'o-1'), false);
  assert.throws(() => registry.healthyInstances('orders'), UnknownServiceError);
});

test('evictExpired counts removed instances', () => {
  const { clock, registry } = setup();
  registry.register('orders', 'o-1', 'a');
  registry.register('users', 'u-1', 'b');
  clock.t = 500;
  registry.register('orders', 'o-2', 'c');
  clock.t = 1000;
  assert.equal(registry.evictExpired(), 2);
  assert.equal(registry.evictExpired(), 0);
  assert.deepEqual(ids(registry, 'orders'), ['o-2']);
});

test('invalid arguments are rejected', () => {
  const { registry } = setup();
  assert.throws(() => registry.register('', 'i', 'a'), TypeError);
  assert.throws(() => registry.register('s', ' ', 'a'), TypeError);
  assert.throws(() => registry.register('s', 'i'), TypeError);
  assert.throws(() => new ServiceRegistry({ ttlMs: 0 }), RangeError);
});

test('the client round-robins and skips expired instances', () => {
  const { clock, registry, client } = setup();
  for (const [id, addr] of [['o-1', 'a'], ['o-2', 'b'], ['o-3', 'c']]) registry.register('orders', id, addr);
  assert.deepEqual([1, 2, 3, 4].map(() => client.nextInstance('orders').address), ['a', 'b', 'c', 'a']);
  clock.t = 600;
  registry.heartbeat('orders', 'o-1');
  registry.heartbeat('orders', 'o-3');
  clock.t = 1000; // o-2 expires; the counter is 4 and 4 % 2 === 0
  assert.deepEqual([1, 2, 3].map(() => client.nextInstance('orders').address), ['a', 'c', 'a']);
});

test('client errors do not advance the counter', () => {
  const { registry, client } = setup();
  assert.throws(() => client.nextInstance('orders'), UnknownServiceError);
  registry.register('orders', 'o-1', 'a');
  registry.register('orders', 'o-2', 'b');
  assert.equal(client.nextInstance('orders').address, 'a');
});
