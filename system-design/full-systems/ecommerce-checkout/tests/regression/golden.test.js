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
import { SCENARIOS } from '../../scripts/scenarios.js';
import { runAll } from '../../src/simulation.js';

const golden = (name) => JSON.parse(readFileSync(new URL(`./golden/${name}.json`, import.meta.url), 'utf8'));
const plain = (v) => JSON.parse(JSON.stringify(v));

describe('worked examples match their golden files', () => {
  for (const [name, fn] of Object.entries(SCENARIOS)) {
    it(name, async () => assert.deepEqual(plain(await fn()), golden(name)));
  }
});

describe('the load simulation matches its golden file', () => {
  const sim = plain(runAll());
  const day = (i) => sim.normalDay[i];

  it('is identical to load_test.json', () => assert.deepEqual(sim, golden('load_test')));

  it('normal day: the naive design double-orders, double-charges, leaves holds and loses events; the saga does none of it', () => {
    const naive = day(0);
    // A normal day is too quiet for read-then-write to oversell; the flash_naive scenario shows it.
    for (const k of ['doubleOrders', 'doubleCharged', 'openAuths', 'lostEvents', 'shippedTwice', 'staleOrders']) assert.ok(naive[k] > 0, `naive ${k}`);
    for (const r of sim.normalDay.slice(1)) for (const k of ['doubleOrders', 'doubleCharged', 'oversold', 'openAuths', 'lostEvents', 'shippedTwice', 'staleOrders']) assert.equal(r[k], 0, `${r.config} ${k}`);
  });

  it('holds without a TTL leak stock; with a TTL nothing is left held', () => {
    assert.ok(day(1).leakedUnits > 1000);
    assert.equal(day(2).leakedUnits, 0);
  });

  it('degradation and then the fallback processor cut the errors of the brownout', () => {
    assert.ok(day(3).serverErrorPct < day(2).serverErrorPct);
    assert.ok(day(4).serverErrorPct < day(3).serverErrorPct);
    assert.ok(day(3).recsServedPct < 95 && day(3).recsServedPct > 50, 'recommendations off only during the brownout');
    assert.ok(day(4).recsServedPct > day(3).recsServedPct, 'and for less of it once B takes over');
    assert.ok(day(3).shed < day(2).shed, 'fewer checkouts shed for lack of a slot');
  });

  it('every step has a p50, p95 and p99, and authorize dominates pay', () => {
    const step = (s) => sim.steps.find((x) => x.step === s);
    for (const s of sim.steps) assert.ok(s.count > 0 && s.p50Ms <= s.p95Ms && s.p95Ms <= s.p99Ms, s.step);
    assert.ok(step('authorize').p50Ms > 0.5 * step('pay').p50Ms);
  });

  it('flash sale: never oversold; buckets remove the hot partition; the room keeps bots to about their share', () => {
    const [one, buckets, room, noTtl] = sim.flashSale;
    for (const r of sim.flashSale) assert.equal(r.oversold, 0, r.config);
    assert.equal(one.hottestPartitionPct, 100);
    assert.ok(one.startErrorPct > 50);
    assert.ok(buckets.hottestPartitionPct < 10 && buckets.startErrorPct === 0);
    assert.ok(buckets.checkoutP99Ms < one.checkoutP99Ms);
    assert.ok(buckets.botSharePct > 40, 'without a queue the bots take most units');
    assert.ok(room.botSharePct < 2 * room.botShareOfShoppersPct);
    assert.equal(room.unitsSold, 10_000);
    assert.ok(noTtl.heldAtEnd > 0 && noTtl.stillWaitingAtEnd > 0, 'without a TTL abandoned holds keep units and people wait forever');
  });
});
