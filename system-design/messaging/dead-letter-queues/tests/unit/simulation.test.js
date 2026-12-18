/**
 * The simulation is deterministic, and the capacity plan is arithmetic
 * on stated assumptions.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ASSUMPTIONS, capacityPlan, planAt } from '../../src/capacity.js';
import { runSim, WORKLOAD } from '../../src/simulation.js';

const small = { ...WORKLOAD, durationSec: 60, endSec: 120, fullOutage: { fromSec: 10, toSec: 15 }, poisonBurst: { atSec: 20, orders: 20, overSec: 1 }, warehouseOutage: { warehouse: 'w-3', fromSec: 30, toSec: 40 } };

describe('simulation', () => {
  it('same seed, same numbers', () => {
    const cfg = { name: 'x', strategy: 'retry-topics', parking: true };
    const a = runSim(cfg, { workload: small }).row;
    const b = runSim(cfg, { workload: small }).row;
    assert.deepEqual(a, b);
    assert.ok(a.messages > 20_000);
    assert.equal(a.dlq, 20, 'the poison orders, and nothing else (every transient failure recovered within the tiers)');
    assert.equal(a.outOfOrder, 0);
  });

  it('a different seed gives different arrivals', () => {
    const cfg = { name: 'x', strategy: 'retry-topics', parking: true };
    const a = runSim(cfg, { workload: small }).row;
    const b = runSim(cfg, { workload: { ...small, seed: 7 } }).row;
    assert.notEqual(a.messages, b.messages);
  });
});

describe('capacity plan', () => {
  it('partitions and instances follow from peak rate, cost per message and target utilisation', () => {
    const p = planAt(1);
    assert.equal(p.avgPerSec, 2_000);
    assert.equal(p.peakPerSec, 8_000);
    // 8,000/s x 7 ms = 56 busy workers; at 50% utilisation 112, rounded up to a multiple of 32
    assert.equal(p.partitions, 128);
    assert.equal(p.consumerInstances, 128 / ASSUMPTIONS.partitionsPerInstance);
    assert.deepEqual(p.tierPerSec, [80, 24, 2]);
    assert.equal(p.dlqPerDay, 17_280);
  });

  it('a storm without a breaker writes 60x the entries of one with a breaker', () => {
    const p = planAt(1);
    assert.equal(p.stormEntriesNoBreaker / p.stormEntriesBreaker, 60);
    assert.ok(p.dlqMaxEntries > p.stormEntriesNoBreaker, 'the size limit is above a full storm: evictions mean data loss');
  });

  it('10x and 100x scale linearly in the plan (the README says what does not)', () => {
    const [one, ten, hundred] = capacityPlan().at;
    assert.equal(ten.peakPerSec, 10 * one.peakPerSec);
    assert.equal(hundred.dlqPerDay, 100 * one.dlqPerDay);
  });
});
