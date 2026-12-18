/**
 * Golden regression: every worked example and the load simulation must
 * give exactly the numbers in tests/regression/golden/*.json (same seed,
 * virtual clock). A change in behaviour shows up here as a diff; when the
 * change is intended, run `make golden` and review the JSON.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { describe, it } from 'node:test';
import { runAll } from '../../src/simulation.js';
import { SCENARIOS } from '../../scripts/scenarios.js';

const golden = async (name) => JSON.parse(await readFile(new URL(`golden/${name}.json`, import.meta.url), 'utf8'));
const plain = (v) => JSON.parse(JSON.stringify(v));

describe('worked examples match their golden files', () => {
  for (const [name, fn] of Object.entries(SCENARIOS)) {
    it(name, async () => {
      assert.deepEqual(plain(await fn()), await golden(name));
    });
  }
});

describe('load simulation matches tests/regression/golden/load_test.json', () => {
  it('6 configs and 2 storm runs, same seed, same numbers', async () => {
    assert.deepEqual(plain(runAll()), await golden('load_test'));
  });

  it('the headline claims of the README hold in the golden numbers', async () => {
    const g = await golden('load_test');
    const by = Object.fromEntries(g.results.map((r) => [r.config, r]));
    const naive = by['naive: retry everything in place'];
    const classified = by['classified, transient retried in place'];
    const noPark = by['retry topics, no parking lot'];
    const park = by['retry topics + parking lot'];
    const ds = by['retry topics + parking lot + downstream breaker'];
    const four = by['retry topics + parking lot, 4 partitions'];
    assert.ok(naive.p50Ms > 1000 * park.p50Ms, 'in-place retries block the partition: p50 in tens of seconds');
    assert.ok(naive.maxLag > 100 * park.maxLag);
    assert.ok(naive.dlq > 10 * park.dlq && naive.rejected === 0, 'unclassified: business errors and poison retried, then dead-lettered');
    assert.ok(classified.p50Ms < naive.p50Ms && classified.rejected > 0);
    assert.ok(noPark.outOfOrder > 1000 && noPark.wrongFinalStatus > 1000, 'retry topics without a parking lot break per-key order');
    assert.equal(park.outOfOrder, 0);
    assert.equal(park.wrongFinalStatus, 0);
    assert.ok(park.p50Ms < 20 && park.p99Ms > 600_000, 'p50 unaffected; the p99 is the 10 minute tier');
    assert.ok(ds.retries['5s'] < park.retries['5s'] / 2, 'the downstream breaker stops retrying into a full outage');
    assert.ok(ds.pausedSec >= 20 && ds.breakerOpens.downstream >= 1);
    assert.ok(four.p50Ms > 20 * park.p50Ms, 'half the partitions: the slow calls queue');
    for (const r of g.results) assert.equal(r.notFinished, 0);
    const [alertOnly, breaker] = g.storm.rows;
    assert.ok(alertOnly.dlq > 20 * breaker.dlq, 'the storm breaker keeps a bad deploy out of the DLQ');
    assert.ok(alertOnly.dlqEvicted > 0 && breaker.dlqEvicted === 0, 'without it the size limit evicts entries');
    assert.ok(alertOnly.alertAfterSec <= 1 && breaker.alertAfterSec <= 1, 'the alert fires within a second either way');
    assert.ok(breaker.pausedSec >= 50 && breaker.maxLag > 10_000, 'the cost: messages wait in the log');
    assert.equal(breaker.notFinished, 0);
  });

  it('the worked examples show what the README says', async () => {
    const r = await golden('redrive');
    const [unlimited, r200, r50] = r.rates;
    assert.ok(unlimited.failedAgain > 1000 && unlimited.liveDeadLettered > 0, 'an unlimited redrive into a shedding downstream fails again and hurts live traffic');
    assert.ok(r200.failedAgain === 0 && r200.liveSentToRetry > 0);
    assert.ok(r50.failedAgain === 0 && r50.liveSentToRetry === 0 && r50.overloaded503 === 0);
    assert.equal(r.dedupe.workerCrash.effects, 1000);
    assert.equal(r.dedupe.ambiguousTimeouts[1].doubleShipments, 5);
    const s = await golden('storm');
    assert.equal(s.runs[1].byFingerprint.find((f) => f.class === 'TypeError').stackHash, s.runs[0].byFingerprint.find((f) => f.class === 'TypeError').stackHash);
    const o = await golden('ordering');
    assert.equal(o.rows.find((x) => x.strategy === 'retry topics + parking lot').orderAStatus, 'SHIPPED');
  });
});
