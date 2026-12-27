/**
 * Every worked example in the README and the load simulation is
 * deterministic: rerun them and compare with tests/regression/golden.
 * Then check the headline claims the README makes from those numbers, so
 * a regenerated golden cannot silently contradict the text.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { runAll } from '../../src/simulation.js';
import { SCENARIOS } from '../../scripts/scenarios.js';

const golden = (name) => JSON.parse(readFileSync(new URL(`./golden/${name}.json`, import.meta.url), 'utf8'));
const plain = (v) => JSON.parse(JSON.stringify(v));

describe('worked examples match their golden files', () => {
  for (const [name, fn] of Object.entries(SCENARIOS)) {
    it(name, async () => assert.deepEqual(plain(await fn()), golden(name)));
  }
});

describe('the load simulation matches its golden file', () => {
  const sim = plain(runAll());
  const row = (rows, config) => rows.find((r) => r.config === config);

  it('is identical to load_test.json', () => assert.deepEqual(sim, golden('load_test')));

  it('stateful behind round robin logs people out and loses items; stateless loses nothing', () => {
    const rr = row(sim.results, 'stateful, round robin');
    const sl = row(sim.results, 'stateless, session store');
    assert.ok(rr.loggedOut > rr.requests * 0.3, 'a large share of requests land on an instance that never saw the session');
    assert.ok(rr.itemsLost > 0 && rr.brokenCheckouts > 0);
    assert.ok(rr.sessionsDestroyed > 0, 'scale-in destroys the sessions held by the removed instances');
    assert.equal(sl.loggedOut, 0);
    assert.equal(sl.itemsLost, 0);
    assert.equal(sl.brokenCheckouts, 0);
    assert.equal(sl.sessionsDestroyed, 0);
    assert.equal(sl.staleViewPct, 0, 'read-your-writes holds');
  });

  it('the local rate limit grows with the fleet; the shared one does not', () => {
    const rr = row(sim.results, 'stateful, round robin');
    const sl = row(sim.results, 'stateless, session store');
    const [at2, at8] = rr.botAllowedPerSec;
    assert.ok(at8 > 3 * at2, `local limiter at 8 instances lets ${at8} req/s through vs ${at2} at 2`);
    assert.ok(Math.max(...sl.botAllowedPerSec) <= 2.1, 'shared limit: 20 per 10 s whatever the fleet size');
  });

  it('the store hop costs latency, tokens cost less of it', () => {
    const rr = row(sim.results, 'stateful, round robin');
    const sl = row(sim.results, 'stateless, session store');
    const tk = row(sim.results, 'stateless, signed tokens');
    assert.ok(sl.p50Ms > rr.p50Ms && sl.p99Ms > rr.p99Ms);
    assert.ok(tk.hopsPerRequest < sl.hopsPerRequest);
    assert.ok(tk.p50Ms < sl.p50Ms);
  });

  it('reading the cart from a lagging replica without read-your-writes shows stale carts', () => {
    assert.ok(row(sim.results, 'stateless, replica reads, no read-your-writes').staleViewPct > 5);
  });

  it('rolling deploy: only the graceful drain has zero errors', () => {
    const d = (c) => row(sim.deploy.rows, c);
    assert.ok(d('stateless, hard kill').errors > 0);
    assert.ok(d('stateless, close listener first').errors > 0);
    assert.equal(d('stateless, graceful drain').errors, 0);
    assert.ok(d('stateful (sticky), graceful drain').loggedOut > 0, 'draining does not save in-process sessions');
  });

  it('a checkout without an answer keeps its items: nothing is lost in the hard-kill rows', () => {
    for (const r of [row(sim.results, 'stateless, session store, hard kill'), row(sim.deploy.rows, 'stateless, hard kill')]) {
      assert.ok(r.unansweredCheckouts > 100);
      assert.equal(r.itemsLost, 0);
      assert.equal(r.brokenCheckouts, 0);
    }
  });

  it('store outage: tokens keep login and browse up; failover after 2 s cuts the errors', () => {
    const o = (c) => row(sim.outage.rows, c);
    const store = o('session store, no failover');
    const tokens = o('signed tokens, no failover');
    const fo = o('session store, replica promoted after 2 s');
    assert.equal(store.okDuringOutagePct.login, 0);
    assert.equal(tokens.okDuringOutagePct.login, 100);
    assert.equal(tokens.okDuringOutagePct.cart, 0, 'the cart still lives in the store');
    assert.ok(fo.errorPct < store.errorPct / 3);
    assert.ok(fo.lostWrites >= 1, 'async replication: the writes not yet replicated are lost');
  });
});
