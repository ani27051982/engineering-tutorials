// Regression: fixtures/regression/canary.json (known FNV-1a values, stages and scripts)
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import {
  CANARY_STAGES,
  CanaryError,
  CanaryRelease,
  fnv1a32,
  stableBucket,
} from '../../microservices/canary/canary-release.js';

const fixture = loadFixture('canary');

test('canary: stages', () => {
  assert.deepEqual([...CANARY_STAGES], fixture.stages);
});

for (const h of fixture.hashes) {
  test(`canary: fnv1a32 of ${JSON.stringify(h.key)}`, () => {
    assert.equal(fnv1a32(h.key), h.fnv1a32);
    assert.equal(stableBucket(h.key), h.bucket);
  });
}

for (const c of fixture.cases) {
  test(`canary: ${c.name}`, async () => {
    const release = new CanaryRelease(
      () => ({ status: 200, body: 'stable' }),
      () => ({ status: c.canary_status, body: 'canary' }),
      c.config.threshold_per_mille,
      c.config.min_requests,
    );
    const pair = (m) => [m.requests, m.errors];
    const ops = {
      promote: () => release.promote(),
      rollback: () => release.rollback() ?? null,
      record: (version, ok) => release.record(version, ok) ?? null,
      percent: () => release.percent(),
      state: () => release.state(),
      route: (user) => release.route(user),
      bucket: (key) => stableBucket(key),
      serve: async (user) => {
        const response = await release.serve(user, { method: 'GET', path: '/', headers: {} });
        return `${response.body}:${response.status}`;
      },
      metrics: (version) => pair(release.metrics(version)),
      stage_metrics: () => pair(release.stageMetrics()),
    };
    const actual = [];
    for (const [op, ...args] of c.ops) {
      try {
        actual.push(await ops[op](...args));
      } catch (err) {
        assert.ok(err instanceof CanaryError, `${op}: ${err}`);
        actual.push(ERROR);
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
