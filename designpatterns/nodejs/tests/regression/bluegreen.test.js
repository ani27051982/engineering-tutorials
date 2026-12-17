// Regression: fixtures/regression/bluegreen.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { BlueGreenDeployment, DeploymentError } from '../../microservices/bluegreen/blue-green.js';

for (const c of loadFixture('bluegreen').cases) {
  test(`blue/green: ${c.name}`, async () => {
    // A version answers /health with 503 when listed as unhealthy, any other path with its name.
    const handlerFor = (version) => ({ path }) =>
      path === '/health'
        ? { status: c.unhealthy.includes(version) ? 503 : 200, body: 'health' }
        : { status: 200, body: version };
    const bg = new BlueGreenDeployment(c.initial_version, handlerFor(c.initial_version));
    const ops = {
      deploy: (v) => bg.deploy(v, handlerFor(v)),
      begin_switch: () => bg.beginSwitch(),
      complete_switch: () => bg.completeSwitch(),
      switch_over: () => bg.switchOver(),
      rollback: () => bg.rollback(),
      abort_switch: () => bg.abortSwitch() ?? null,
      live: () => bg.live(),
      version: (env) => bg.versionOf(env),
      is_switching: () => bg.isSwitching(),
      serve: async (path) => (await bg.handle({ method: 'GET', path, headers: {} })).body,
    };
    const actual = [];
    for (const [op, ...args] of c.ops) {
      try {
        actual.push(await ops[op](...args));
      } catch (err) {
        assert.ok(err instanceof DeploymentError, `${op}: ${err}`);
        actual.push(ERROR);
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
