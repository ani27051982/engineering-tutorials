// Unit tests: microservices/fallback
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { FallbackChain, FallbackSource, NoFallbackLeftError } from '../../microservices/fallback/fallback.js';

function engine() {
  const e = {
    healthy: true,
    version: 0,
    recommend: async (user) => {
      if (!e.healthy) throw new Error('engine down');
      e.version += 1;
      return `recs-${user}-v${e.version}`;
    },
  };
  return e;
}

test('primary success is returned and cached', async () => {
  const chain = new FallbackChain(engine().recommend, () => 'bestsellers');
  assert.deepEqual(await chain.get('u1'), { value: 'recs-u1-v1', source: FallbackSource.PRIMARY });
  assert.equal(chain.cached('u1'), 'recs-u1-v1');
});

test('a failure serves the last known good value, then refreshes', async () => {
  const e = engine();
  const chain = new FallbackChain(e.recommend, () => 'bestsellers');
  await chain.get('u1');
  e.healthy = false;
  assert.deepEqual(await chain.get('u1'), { value: 'recs-u1-v1', source: 'cache' });
  e.healthy = true;
  await chain.get('u1');
  e.healthy = false;
  assert.equal((await chain.get('u1')).value, 'recs-u1-v2');
});

test('a cache miss uses the default, which is not cached', async () => {
  const e = engine();
  e.healthy = false;
  const chain = new FallbackChain(e.recommend, () => 'bestsellers');
  assert.deepEqual(await chain.get('u9'), { value: 'bestsellers', source: 'default' });
  assert.equal(chain.cached('u9'), undefined);
});

test('a failing default moves on to an error listing every step', async () => {
  const e = engine();
  e.healthy = false;
  const chain = new FallbackChain(e.recommend, () => {
    throw new Error('defaults file missing');
  });
  const err = await chain.get('u1').catch((x) => x);
  assert.ok(err instanceof NoFallbackLeftError);
  assert.deepEqual(err.failures, { primary: 'engine down', cache: 'no cached value', default: 'defaults file missing' });
  assert.equal(err.statusCode, 503);
});

test('without a default a miss is an error', async () => {
  const e = engine();
  e.healthy = false;
  const err = await new FallbackChain(e.recommend).get('u1').catch((x) => x);
  assert.equal(err.key, 'u1');
  assert.equal(err.failures.default, 'no default configured');
});
