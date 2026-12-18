/**
 * The virtual-clock load test on a shorter workload: deterministic, and
 * the stateless configs lose nothing while the fleet scales.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { STATEFUL, STATELESS } from '../../src/app.js';
import { runDeploy, runOutage, runScaling, WORKLOAD } from '../../src/simulation.js';

const SHORT = {
  ...WORKLOAD,
  durationSec: 60,
  phases: [{ fromSec: 0, usersPerSec: 5 }, { fromSec: 20, usersPerSec: 15 }, { fromSec: 40, usersPerSec: 5 }],
  scale: [{ atSec: 0, instances: 2 }, { atSec: 18, instances: 6 }, { atSec: 40, instances: 3 }],
};

describe('simulation', () => {
  it('same seed, same numbers', () => {
    const a = runScaling({ name: 'x', options: STATELESS }, SHORT);
    const b = runScaling({ name: 'x', options: STATELESS }, SHORT);
    assert.deepEqual(a, b);
    assert.equal(a.notFinished, 0);
  });

  it('stateless with a graceful drain: no errors, no lost session, no lost item while scaling', () => {
    const r = runScaling({ name: 'stateless', options: STATELESS }, SHORT);
    assert.equal(r.errors, 0);
    assert.equal(r.loggedOut, 0);
    assert.equal(r.itemsLost, 0);
    assert.equal(r.staleViews, 0);
    assert.equal(r.checkouts, r.users);
    assert.ok(r.hopsPerRequest > 2);
  });

  it('stateful behind round robin: users are logged out and items vanish', () => {
    const r = runScaling({ name: 'stateful', options: STATEFUL }, SHORT);
    assert.ok(r.loggedOut > r.users);
    assert.ok(r.itemsLost > 0);
    assert.ok(r.botAllowedPerSec[1] > 2 * r.botAllowedPerSec[0], 'the local limit grows with the fleet');
  });

  it('rolling deploy: hard kill refuses requests, a graceful drain does not', () => {
    const hard = runDeploy({ name: 'hard', options: STATELESS, shutdown: 'hard' }, SHORT, { usersPerSec: 10, startSec: 5, durationSec: 60 });
    const soft = runDeploy({ name: 'soft', options: STATELESS, shutdown: 'graceful' }, SHORT, { usersPerSec: 10, startSec: 5, durationSec: 60 });
    assert.ok(hard.refused > 0);
    assert.equal(soft.errors, 0);
    assert.ok(soft.deploySec > hard.deploySec, 'draining makes the deploy slower');
  });

  it('store outage: errors without failover, far fewer with a promoted replica', () => {
    const none = runOutage({ name: 'n', options: STATELESS, failoverAfterMs: null }, SHORT, { usersPerSec: 10, durationSec: 40, downFromSec: 10 });
    const fo = runOutage({ name: 'f', options: STATELESS, failoverAfterMs: 2000 }, SHORT, { usersPerSec: 10, durationSec: 40, downFromSec: 10 });
    assert.ok(none.errors > 2 * fo.errors);
    assert.equal(none.okDuringOutagePct.checkout, 0);
  });
});
