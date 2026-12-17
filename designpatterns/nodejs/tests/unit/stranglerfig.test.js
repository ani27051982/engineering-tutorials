// Unit tests: microservices/stranglerfig
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  LEGACY,
  MODERN,
  RouteMode,
  StranglerError,
  StranglerRouter,
} from '../../microservices/stranglerfig/strangler-router.js';

function build({ modernBody = (path) => `modern ${path}` } = {}) {
  const calls = { legacy: 0, modern: 0 };
  const router = new StranglerRouter(
    ({ path }) => (calls.legacy++, { status: 200, body: `legacy ${path}` }),
    ({ path }) => (calls.modern++, { status: 200, body: modernBody(path) }),
  );
  return { router, calls };
}

test('everything is legacy at first', async () => {
  const { router, calls } = build();
  assert.equal(router.route('/orders/1'), LEGACY);
  assert.equal((await router.handle({ path: '/orders/1' })).body, 'legacy /orders/1');
  assert.deepEqual(calls, { legacy: 1, modern: 0 });
  assert.deepEqual(router.routes(), []);
});

test('migrate sends the prefix and its sub-paths to modern', async () => {
  const { router } = build();
  router.migrate('/orders');
  assert.equal(router.route('/orders'), MODERN);
  assert.equal(router.route('/orders/1/items'), MODERN);
  assert.equal(router.route('/ordersx'), LEGACY);
  assert.equal((await router.handle({ method: 'POST', path: '/orders' })).body, 'modern /orders');
  assert.deepEqual(router.routes(), [`/orders=${RouteMode.MIGRATED}`]);
});

test('rollback returns the route to legacy or to the next shorter prefix', () => {
  const { router } = build();
  router.migrate('/orders');
  router.shadow('/orders/export');
  assert.equal(router.route('/orders/export/1'), LEGACY, 'longest prefix (shadow) decides');
  router.rollback('/orders/export');
  assert.equal(router.route('/orders/export/1'), MODERN);
  router.rollback('/orders');
  assert.equal(router.route('/orders/export/1'), LEGACY);
});

for (const prefix of ['', 'orders', '/orders/', '//', null]) {
  test(`invalid prefix ${JSON.stringify(prefix)} is rejected`, () => {
    const { router } = build();
    assert.throws(() => router.migrate(prefix), StranglerError);
    assert.throws(() => router.shadow(prefix), StranglerError);
  });
}

test('state errors: double migrate, shadow over a route, rollback of nothing', () => {
  const { router } = build();
  router.migrate('/a');
  assert.throws(() => router.migrate('/a'), /already migrated/);
  assert.throws(() => router.shadow('/a'), StranglerError);
  assert.throws(() => router.rollback('/b'), StranglerError);
  router.shadow('/b');
  assert.throws(() => router.shadow('/b'), StranglerError);
  router.migrate('/b'); // shadow -> migrated is the normal path
  assert.deepEqual(router.routes(), ['/a=migrated', '/b=migrated']);
});

test('shadow answers from legacy and logs differences', async () => {
  const { router, calls } = build();
  router.shadow('/search');
  const response = await router.handle({ path: '/search/shoes' });
  assert.equal(response.body, 'legacy /search/shoes');
  assert.equal(calls.modern, 1);
  assert.deepEqual(router.mismatches(), [
    'GET /search/shoes legacy=200:legacy /search/shoes modern=200:modern /search/shoes',
  ]);
});

test('identical shadow answers are not logged', async () => {
  const { router } = build({ modernBody: (path) => `legacy ${path}` });
  router.shadow('/search');
  await router.handle({ path: '/search' });
  assert.deepEqual(router.mismatches(), []);
});

test('the root prefix completes the migration', () => {
  const { router } = build();
  router.migrate('/');
  assert.equal(router.route('/anything/at/all'), MODERN);
});

test('legacy errors propagate unchanged', async () => {
  const router = new StranglerRouter(() => {
    throw new Error('monolith down');
  }, () => ({ status: 200, body: '' }));
  await assert.rejects(router.handle({ path: '/x' }), /monolith down/);
});
