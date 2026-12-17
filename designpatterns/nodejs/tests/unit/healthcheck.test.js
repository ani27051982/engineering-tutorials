// Unit tests: microservices/healthcheck
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { HealthChecker, HealthStatus, down, up } from '../../microservices/healthcheck/health-check.js';

function switchCheck() {
  const s = { result: up('ok'), runs: 0 };
  s.check = () => {
    s.runs += 1;
    return s.result;
  };
  return s;
}

function rig(ttlMs = 0) {
  let t = 0;
  const clock = { now: () => t, set: (v) => (t = v) };
  const db = switchCheck();
  const recs = switchCheck();
  const health = new HealthChecker({ now: clock.now, ttlMs });
  health.register('database', true, db.check);
  health.register('recommendations', false, recs.check);
  return { health, db, recs, clock };
}

test('all up', async () => {
  const report = await rig().health.readiness();
  assert.equal(report.status, HealthStatus.UP);
  assert.equal(report.httpStatus, 200);
  assert.deepEqual(report.components.database, { name: 'database', status: 'UP', critical: true, details: 'ok' });
});

test('a non-critical component down is DEGRADED but still 200', async () => {
  const { health, recs } = rig();
  recs.result = down('engine timeout');
  const report = await health.readiness();
  assert.deepEqual([report.status, report.httpStatus], ['DEGRADED', 200]);
  assert.equal(report.components.recommendations.details, 'engine timeout');
});

test('a critical component down is 503 but liveness stays 200', async () => {
  const { health, db } = rig();
  db.result = down('connection refused');
  assert.equal((await health.readiness()).httpStatus, 503);
  assert.deepEqual(await health.liveness(), { status: 'UP', httpStatus: 200, components: {} });
  assert.equal(db.runs, 1);
});

test('results are cached for the ttl', async () => {
  const { health, db, clock } = rig(1000);
  await health.readiness();
  db.result = down('gone');
  clock.set(999);
  assert.equal((await health.readiness()).status, 'UP');
  clock.set(1000);
  assert.equal((await health.readiness()).status, 'DOWN');
  assert.equal(db.runs, 2);
});

test('a throwing or rejecting check is DOWN with its message', async () => {
  const health = new HealthChecker({ now: () => 0, ttlMs: 0 });
  health.register('database', true, () => {
    throw new Error('pool exhausted');
  });
  health.register('cache', false, async () => Promise.reject(new Error('timeout')));
  const report = await health.readiness();
  assert.equal(report.status, 'DOWN');
  assert.match(report.components.database.details, /pool exhausted/);
  assert.match(report.components.cache.details, /timeout/);
});

test('a broken process fails liveness', async () => {
  let alive = true;
  const health = new HealthChecker({ now: () => 0, ttlMs: 0, livenessProbe: () => (alive ? up() : down('deadlock')) });
  assert.equal((await health.liveness()).httpStatus, 200);
  alive = false;
  assert.deepEqual(await health.liveness(), { status: 'DOWN', httpStatus: 503, components: {} });
});

test('no components is UP', async () => {
  assert.deepEqual(await new HealthChecker({ now: () => 0, ttlMs: 0 }).readiness(), { status: 'UP', httpStatus: 200, components: {} });
});

test('registration errors', () => {
  const { health, db } = rig();
  assert.throws(() => health.register('database', false, db.check));
  assert.throws(() => health.register('', false, db.check), TypeError);
  assert.throws(() => new HealthChecker({ now: () => 0, ttlMs: -1 }), RangeError);
});
