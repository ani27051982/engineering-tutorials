/**
 * Golden regression: every worked example and the load simulation must
 * give exactly the numbers in tests/regression/golden/*.json (same seed,
 * virtual clock). A change in behaviour shows up here as a diff; when the
 * change is intended, run `make golden` and review the JSON.
 *
 * @author Animesh Kumar Dubey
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
  it('7 API configs and 5 queue configs, same seed, same numbers', async () => {
    assert.deepEqual(plain(runAll()), await golden('load_test'));
  });

  it('the headline claims of the README hold in the golden numbers', async () => {
    const g = await golden('load_test');
    const by = Object.fromEntries(g.spiky.results.map((r) => [r.config, r]));
    const od = by['on demand'];
    assert.ok(od.throttledPct === 0 && od.coldPct < 1 && od.p99Ms < 150, 'on demand absorbs 15x spikes with under 1% cold starts');
    assert.ok(od.coldP50Ms > 5 * od.p50Ms && od.p999Ms > 3 * od.warmP99Ms, 'cold starts are the latency tail');
    assert.ok(od.scaledToZero > 100, 'instances scale to zero in the quiet gap');
    const pc = by['provisioned 200'];
    assert.ok(pc.coldStarts < od.coldStarts / 10 && pc.p999Ms < od.p999Ms / 2, 'provisioned concurrency removes most cold starts');
    assert.ok(pc.costUsd > 1.5 * od.costUsd, 'and costs more for a spiky load');
    assert.ok(by['reserved 150 (a cap)'].throttleReasons.function > 10_000, 'a reservation below the peak throttles the API');
    const noisy = by['noisy neighbour, no reservation'];
    assert.ok(noisy.throttledPct > 50 && noisy.throttleReasons.account > 100_000, 'a batch neighbour starves the API of the account limit');
    assert.ok(by['noisy neighbour, API reserved 500'].throttledPct < 1, 'reserved concurrency protects it');
    const small = by['fleet of 6 containers (base load)'];
    const big = by['fleet of 60 containers (peak)'];
    assert.ok(small.errorPct > 50 && small.p99Ms > 1000, 'a fleet sized for the base load melts in the spike');
    assert.ok(big.p99Ms < od.p99Ms && big.costUsd > od.costUsd, 'a fleet sized for the peak is faster and dearer for spiky traffic');
    const q = Object.fromEntries(g.queue.results.map((r) => [r.config, r]));
    const unordered = q['unordered, 32 concurrent batches'];
    assert.ok(unordered.inversions > 100 && unordered.staleKeys > 0, 'unordered consumers apply updates out of order');
    const lanes = q['ordered, 8 partitions x 4 lanes'];
    const one = q['ordered, 8 partitions x 1 lane'];
    assert.ok(lanes.inversions === 0 && one.inversions === 0, 'ordered lanes keep per-key order');
    assert.ok(one.p99AgeMs > 10 * lanes.p99AgeMs, 'one lane per partition cannot keep up; 4 lanes can');
    assert.ok(q['ordered 8 x 4, one customer is 25% of traffic'].catchUpSec > 10 * lanes.catchUpSec + 10, 'a hot key cannot be spread over lanes');
    assert.equal(q['ordered 8 x 4, consumers 8 -> 32 at 20 s'].rebalance.lanesMoved, 24);
    assert.ok(g.queue.results.every((r) => r.done && r.duplicates === 0 && r.dlq === 0), 'everything delivered, nothing applied twice, nothing dead-lettered');
  });
});
