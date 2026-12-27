/**
 * Golden regression: every worked example and the load simulation must
 * give exactly the numbers in tests/regression/golden/*.json (same seed,
 * virtual clock). A change in caching behaviour shows up here as a diff;
 * when the change is intended, run `make golden` and review the JSON.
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
  it('7 configs, same seed, same numbers', async () => {
    const want = await golden('load_test');
    assert.deepEqual(plain(await runAll()), want);
  });

  it('the capacity plan sizes a cold start with the hit ratios of the load test', async () => {
    const { cold } = (await golden('capacity')).assumptions;
    const both = (await golden('load_test')).results.find((r) => r.config === 'shield + collapsing');
    assert.deepEqual([cold.edgeHit * 100, cold.shieldHit * 100].map((x) => Math.round(x * 10) / 10), [both.edgeHitPct, both.shieldHitPct]);
  });

  it('the headline claims of the README hold in the golden numbers', async () => {
    const byName = Object.fromEntries((await golden('load_test')).results.map((r) => [r.config, r]));
    const none = byName['no shield'];
    const shield = byName.shield;
    const both = byName['shield + collapsing'];
    assert.ok(shield.originRequests < none.originRequests * 0.75, 'the shield removes at least a quarter of origin requests');
    assert.ok(both.originRequests < shield.originRequests, 'collapsing removes more');
    assert.ok(both.breakingStoryOriginRequests < none.breakingStoryOriginRequests / 3, 'the flash crowd is absorbed');
    const sie = byName['origin down 10-22 s, stale-if-error'];
    const noSie = byName['origin down 10-22 s, no stale-if-error'];
    assert.ok(sie.errorPct < noSie.errorPct && sie.staleIfError > 0);
    const noPurge = byName['edit top 20 at 15 s, no purge'];
    const purge = byName['edit top 20 at 15 s, purge by tag'];
    assert.ok(purge.staleAfterEdit < noPurge.staleAfterEdit / 3);
    assert.ok(purge.staleAfterEdit > 0, 'purge propagation is not instant: some stale reads remain');
  });
});
