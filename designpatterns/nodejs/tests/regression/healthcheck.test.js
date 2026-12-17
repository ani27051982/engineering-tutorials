// Regression: fixtures/regression/healthcheck.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { HealthChecker, down, up } from '../../microservices/healthcheck/health-check.js';

for (const c of loadFixture('healthcheck').cases) {
  test(`health check: ${c.name}`, async () => {
    let now = 0;
    let live = true;
    const health = new HealthChecker({ now: () => now, ttlMs: c.ttl_ms, livenessProbe: () => (live ? up() : down('broken')) });
    const checks = {};
    for (const [name, critical] of c.components) {
      const check = { answer: 'UP', runs: 0 };
      checks[name] = check;
      health.register(name, critical, () => {
        check.runs += 1;
        if (check.answer === 'THROW') throw new Error('check crashed');
        return check.answer === 'UP' ? up() : down('scripted');
      });
    }
    const actual = [];
    for (const [op, ...args] of c.ops) {
      if (op === 'set') {
        checks[args[0]].answer = args[1];
        actual.push(null);
      } else if (op === 'set_live') {
        live = args[0];
        actual.push(null);
      } else if (op === 'runs') {
        actual.push(checks[args[0]].runs);
      } else if (op === 'readiness') {
        now = args[0];
        const r = await health.readiness();
        const components = Object.fromEntries(Object.entries(r.components).map(([n, h]) => [n, h.status]));
        actual.push({ status: r.status, http_status: r.httpStatus, components });
      } else {
        now = args[0];
        const r = await health.liveness();
        actual.push({ status: r.status, http_status: r.httpStatus });
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
