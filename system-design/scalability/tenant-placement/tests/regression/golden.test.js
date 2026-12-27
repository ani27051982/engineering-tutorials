/**
 * Golden regression: every worked example and both simulations must give exactly the numbers in golden/*.json, and
 * what the README says about them must hold. When a change is intended: `make golden`, and read the diff.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { describe, it } from 'node:test';
import { CLAIMS } from '../../scripts/claims.js';
import { SCENARIOS } from '../../scripts/scenarios.js';
import { ASSUMED } from '../../src/sim/capacity.js';

const golden = async (name) => JSON.parse(await readFile(new URL(`golden/${name}.json`, import.meta.url), 'utf8'));

describe('worked examples', () => {
  for (const [name, run] of Object.entries(SCENARIOS)) {
    it(`${name} gives the golden numbers`, async () => {
      assert.deepEqual(JSON.parse(JSON.stringify(await run())), await golden(name));
    });
  }

  it('there is no golden file without an example', async () => {
    const files = await readdir(new URL('golden/', import.meta.url));
    assert.deepEqual(files.sort(), Object.keys(SCENARIOS).map((n) => `${n}.json`).sort());
  });
});

describe('what the README says', () => {
  for (const [name, claims] of Object.entries(CLAIMS)) for (const [claim, holds] of claims) it(claim, async () => assert.ok(holds(await golden(name))));

  it('the capacity plan uses the GB that the simulated day has moved', async () => {
    const { gbMoved } = (await golden('day')).runs.find((r) => r.name === 'mixed' && r.planner);
    assert.equal(ASSUMED.moveGbPerCustomerAndDay, gbMoved / 1000);
  });
});
