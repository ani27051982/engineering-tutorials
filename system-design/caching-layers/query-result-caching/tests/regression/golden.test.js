/**
 * Golden regression: every worked example and the load simulation must give
 * exactly the numbers in tests/regression/golden/*.json. When a change is
 * intended, run `make golden` and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { describe, it } from 'node:test';
import { SCENARIOS } from '../../scripts/scenarios.js';
import { runAll } from '../../src/simulation.js';

const golden = async (name) => JSON.parse(await readFile(new URL(`golden/${name}.json`, import.meta.url), 'utf8'));
const plain = (v) => JSON.parse(JSON.stringify(v));

describe('worked examples match their golden files', () => {
  for (const [name, fn] of Object.entries(SCENARIOS)) {
    it(name, async () => {
      assert.deepEqual(plain(await fn()), await golden(name));
    });
  }

  it('load_test', async () => {
    assert.deepEqual(plain(await runAll()), await golden('load_test'));
  });
});

describe('what the golden numbers must say', () => {
  it('row tags miss arrivals, range tags do not', async () => {
    const [rows, ranges] = [await golden('missing_row'), await golden('range_tags')];
    assert.ok(rows.steps.every((s) => s.wrong.length > 0));
    assert.ok([...ranges.arrivals.steps, ...ranges.leaving.steps].every((s) => s.wrong.length === 0));
    assert.deepEqual(ranges.halfBlind.map((h) => h.wrongAnswers > 0), [true, true, false]);
  });

  it('the simulation: which strategies are ever wrong, and in which order they load the database', async () => {
    const by = Object.fromEntries((await golden('load_test')).results.map((r) => [r.config, r]));
    const wrong = Object.values(by).filter((r) => r.wrongAnswers > 0).map((r) => r.config);
    assert.deepEqual(wrong, ['TTL only, 10 s', 'TTL only, 1 s', 'row tags', 'range tags, no store check']);
    const [inPlace, ranges, groups, none] = ['in place, headroom 5', 'range tags, index', 'group versions', 'no cache'].map((n) => by[n].dbQueries);
    assert.ok(inPlace < ranges && ranges < groups && groups < none);
    assert.ok(by['range tags, index'].testedPerWrite < by['range tags, scan'].testedPerWrite / 10);
    assert.equal(by['range tags, index'].dbQueries, by['range tags, scan'].dbQueries, 'the matcher changes the cost, never the result');
  });

  it('the burst: under the limit, inside the bound, right afterwards', async () => {
    const { burst, results: [naive, , served] } = await golden('write_burst');
    assert.equal(naive.dbPeakInFlight, burst.dbSlots);
    assert.ok(naive.dbPeakQueue > 100);
    assert.ok(served.dbPeakInFlight <= burst.maxLoads);
    assert.ok(served.worstOutOfDateMs <= burst.maxStaleMs);
    assert.equal(served.wrongAfterBurst, 0);
  });

  it('the capacity plan uses the measured numbers', async () => {
    const { measured } = (await golden('capacity')).assumptions;
    const by = Object.fromEntries((await golden('load_test')).results.map((r) => [r.config, r]));
    const widest = (await golden('scaling')).matching.at(-1).index;
    assert.deepEqual(measured, { hitPct: by['range tags, index'].hitPct, groupHitPct: by['group versions'].hitPct, nodesPerWrite: widest.nodesPerWrite, testedPerWrite: widest.testedPerWrite });
  });
});
