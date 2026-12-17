// Unit tests: microservices/canary
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  CANARY,
  CANARY_STAGES,
  CanaryError,
  CanaryRelease,
  CanaryState,
  STABLE,
  VersionMetrics,
  fnv1a32,
  stableBucket,
} from '../../microservices/canary/canary-release.js';

const answer = (status, body) => () => ({ status, body });
const users = (n) => Array.from({ length: n }, (_, i) => `user-${i + 1}`);

test('fnv1a32 known vectors', () => {
  assert.equal(fnv1a32(''), 2166136261);
  assert.equal(fnv1a32('a'), 3826002220);
  assert.equal(fnv1a32('foobar'), 3214735720);
});

test('buckets are in range and stable', () => {
  for (const u of users(200)) {
    const b = stableBucket(u);
    assert.ok(Number.isInteger(b) && b >= 0 && b < 100);
    assert.equal(stableBucket(u), b);
  }
});

test('promotion walks the stages to COMPLETE', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 50);
  assert.deepEqual([release.state(), release.percent()], [CanaryState.PENDING, 0]);
  const seen = [];
  while (release.state() !== CanaryState.COMPLETE) seen.push(release.promote());
  assert.deepEqual(seen, [...CANARY_STAGES]);
  assert.throws(() => release.promote(), CanaryError);
  assert.equal(release.route('anyone'), CANARY);
});

test('the share of users roughly follows the percentage', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 50);
  release.promote();
  release.promote();
  release.promote(); // 25 %
  const onCanary = users(1000).filter((u) => release.route(u) === CANARY).length;
  assert.ok(onCanary > 180 && onCanary < 320, `${onCanary} of 1000`);
});

test('the canary group only grows', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 50);
  let before = new Set();
  for (let i = 0; i < 4; i += 1) {
    release.promote();
    const now = new Set(users(300).filter((u) => release.route(u) === CANARY));
    for (const u of before) assert.ok(now.has(u), `${u} left the canary`);
    before = now;
  }
});

test('automatic rollback when the stage error rate exceeds the threshold', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 100, 10);
  release.promote();
  for (let i = 0; i < 9; i += 1) release.record(CANARY, i !== 0);
  assert.equal(release.state(), CanaryState.RUNNING, 'below min requests nothing is judged');
  release.record(CANARY, false); // 2 errors in 10 = 200 per mille > 100
  assert.deepEqual([release.state(), release.percent()], [CanaryState.ROLLED_BACK, 0]);
  assert.deepEqual(release.metrics(CANARY), new VersionMetrics(10, 2));
});

test('stable errors never count against the canary', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 0);
  release.promote();
  release.record(STABLE, false);
  assert.equal(release.state(), CanaryState.RUNNING);
  assert.deepEqual(release.stageMetrics(), new VersionMetrics(0, 0));
});

test('manual rollback is terminal', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 50);
  release.rollback(); // allowed from PENDING
  assert.equal(release.state(), CanaryState.ROLLED_BACK);
  assert.throws(() => release.rollback(), /already rolled back/);
  assert.throws(() => release.promote(), CanaryError);
});

test('serve routes, records and rolls back', async () => {
  const release = new CanaryRelease(answer(200, 'stable'), answer(500, 'canary'), 0);
  release.promote(); // 1 %: user-1 (bucket 0) is the only one of these on the canary
  assert.equal(stableBucket('user-1'), 0);
  assert.equal((await release.serve('user-2', { path: '/' })).body, 'stable');
  const response = await release.serve('user-1', { path: '/' });
  assert.deepEqual([response.status, response.body], [500, 'canary']);
  assert.equal(release.state(), CanaryState.ROLLED_BACK);
  assert.equal((await release.serve('user-1', { path: '/' })).body, 'stable');
  assert.deepEqual(release.metrics(STABLE), new VersionMetrics(2, 0));
});

test('a crashing canary counts as an error and answers 502', async () => {
  const release = new CanaryRelease(answer(200, 's'), async () => {
    throw new Error('segfault');
  }, 1000);
  release.promote();
  const response = await release.serve('user-1', { path: '/' });
  assert.deepEqual([response.status, response.body], [502, 'canary error: segfault']);
  assert.deepEqual(release.metrics(CANARY), new VersionMetrics(1, 1));
  assert.equal(release.state(), CanaryState.RUNNING, '1000 per mille tolerates everything');
});

for (const [threshold, minRequests] of [[-1, 1], [1001, 1], [50, 0], [2.5, 1]]) {
  test(`invalid settings threshold=${threshold} minRequests=${minRequests}`, () => {
    assert.throws(() => new CanaryRelease(answer(200, 's'), answer(200, 'c'), threshold, minRequests), CanaryError);
  });
}

test('unknown version', () => {
  const release = new CanaryRelease(answer(200, 's'), answer(200, 'c'), 50);
  assert.throws(() => release.record('beta', true), CanaryError);
  assert.throws(() => release.metrics('toString'), CanaryError);
});
