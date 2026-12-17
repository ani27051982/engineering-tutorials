// Unit tests: structural/proxy
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  SlowDataService,
  CachingProxy,
  AccessControlProxy,
  NotFoundError,
  AccessDeniedError,
} from '../../structural/proxy/data-proxy.js';

function clock(start = 0) {
  let t = start;
  return { now: () => t, advance: (ms) => (t += ms) };
}

test('second read is a cache hit (backend called once)', async () => {
  const backend = new SlowDataService({ k: 'v' });
  const proxy = new CachingProxy(backend, clock());
  assert.equal(await proxy.fetch('k'), 'v');
  assert.equal(await proxy.fetch('k'), 'v');
  assert.equal(backend.calls, 1);
  assert.equal(proxy.hits, 1);
  assert.equal(proxy.misses, 1);
});

test('entries expire after the TTL', async () => {
  const c = clock();
  const backend = new SlowDataService({ k: 'v1' });
  const proxy = new CachingProxy(backend, { ttlMs: 100, now: c.now });
  await proxy.fetch('k');
  backend.put('k', 'v2');
  c.advance(99);
  assert.equal(await proxy.fetch('k'), 'v1', 'still cached');
  c.advance(1);
  assert.equal(await proxy.fetch('k'), 'v2', 'expired, refetched');
  assert.equal(backend.calls, 2);
});

test('concurrent reads of one key are coalesced', async () => {
  const backend = new SlowDataService({ k: 'v' });
  const proxy = new CachingProxy(backend);
  const results = await Promise.all([proxy.fetch('k'), proxy.fetch('k'), proxy.fetch('k')]);
  assert.deepEqual(results, ['v', 'v', 'v']);
  assert.equal(backend.calls, 1);
});

test('invalidate forces a refetch', async () => {
  const backend = new SlowDataService({ k: 'v' });
  const proxy = new CachingProxy(backend);
  await proxy.fetch('k');
  proxy.invalidate('k');
  assert.equal(proxy.size, 0);
  await proxy.fetch('k');
  assert.equal(backend.calls, 2);
});

test('missing keys reject with NotFoundError', async () => {
  const proxy = new CachingProxy(new SlowDataService({}));
  await assert.rejects(proxy.fetch('nope'), NotFoundError);
});

test('invalid ttl is rejected', () => {
  assert.throws(() => new CachingProxy(new SlowDataService({}), { ttlMs: 0 }), RangeError);
});

test('access proxy blocks callers without the role, before the backend', async () => {
  const backend = new SlowDataService({ 'salary:sam': '100', 'name:sam': 'Sam' });
  const policy = { 'salary:': 'hr' };
  const guest = new AccessControlProxy(backend, { name: 'guest', roles: [] }, policy);
  const hr = new AccessControlProxy(backend, { name: 'hana', roles: ['hr'] }, policy);
  await assert.rejects(guest.fetch('salary:sam'), AccessDeniedError);
  assert.equal(backend.calls, 0);
  assert.equal(await guest.fetch('name:sam'), 'Sam');
  assert.equal(await hr.fetch('salary:sam'), '100');
});
