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
  it('8 configs and the 1 hour replay, same seed, same numbers', async () => {
    assert.deepEqual(plain(runAll()), await golden('load_test'));
  });

  it('the headline claims of the README hold in the golden numbers', async () => {
    const g = await golden('load_test');
    const by = Object.fromEntries(g.results.map((r) => [r.config.split(/[:(,]/)[0].trim(), r]));
    const base = by.baseline;
    assert.ok(base.p99Ms < 500 && base.errorPct < 0.1 && base.lagAtEnd === 0, 'baseline keeps up');
    assert.ok(base.duplicatesAbsorbed > 1000 && base.dlq > 0, 'duplicates absorbed, poison events dead-lettered');
    assert.ok(by['2 partitions'].p50Ms > 100 * base.p50Ms, 'too few partitions: latency explodes');
    const crash = by['analytics crashes at 60 s'];
    assert.ok(crash.maxLagEvents > 10_000 && crash.catchUpSec !== null && crash.catchUpSec < 60, 'the lagging consumer catches up');
    assert.ok(Math.abs(crash.p99Ms - base.p99Ms) < 10, 'a crashed analytics consumer does not slow orders');
    const thin = by['thin events'];
    const fat = by['state events'];
    assert.ok(thin.callbacksPerOrder > 6 && fat.callbacksPerOrder === 0);
    assert.ok(thin.p50Ms > 50 * fat.p50Ms, 'thin events couple every consumer to the order API');
    assert.ok(thin.bytesPerEvent < fat.bytesPerEvent);
    const orch = by.orchestration;
    assert.ok(orch.messagesPerOrder > base.messagesPerOrder + 2, 'orchestration adds a command per step');
    const rollout = by['schema v3 rollout at 90 s'];
    assert.equal(rollout.dlq, base.dlq, 'a compatible rollout adds no dead letters');
    assert.ok(rollout.upcasts > 0 && rollout.forwardReads > 0);
    const breaking = by['breaking v3 at 90 s'];
    assert.ok(breaking.errorPct > 40 && breaking.dlq > 100 * base.dlq, 'a breaking change without a registry poisons half the orders');
    const replay = g.replay.results;
    assert.ok(replay.every((r) => r.sameResult));
    assert.ok(replay[0].rebuildSec > 10 * replay[2].rebuildSec, '16 partitions rebuild 10x+ faster than 1');
    assert.ok(replay[3].rebuildSec > 3 * replay[2].rebuildSec, 'a skewed key wastes most of the partitions');
  });
});
