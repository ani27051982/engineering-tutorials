// Regression: fixtures/regression/servicediscovery.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { ServiceRegistry, DiscoveryClient } from '../../microservices/servicediscovery/service-discovery.js';

for (const c of loadFixture('servicediscovery').cases) {
  test(`service discovery: ${c.name}`, () => {
    let now = 0;
    const registry = new ServiceRegistry({ ttlMs: c.ttl_ms, now: () => now });
    const client = new DiscoveryClient(registry);
    const run = {
      advance: (ms) => {
        now += ms;
        return null;
      },
      register: (...a) => registry.register(...a) ?? null,
      heartbeat: (...a) => registry.heartbeat(...a) ?? null,
      deregister: (...a) => registry.deregister(...a),
      evict_expired: () => registry.evictExpired(),
      healthy_instances: (s) => registry.healthyInstances(s).map((i) => i.instanceId),
      next_instance: (s) => client.nextInstance(s).address,
    };
    const actual = c.ops.map(([op, ...args]) => {
      try {
        return run[op](...args);
      } catch {
        return ERROR;
      }
    });
    assert.deepEqual(actual, c.expected);
  });
}
