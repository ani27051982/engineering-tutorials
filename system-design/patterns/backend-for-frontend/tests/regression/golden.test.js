/**
 * Golden-file regression: every worked example in the README and the
 * deterministic load simulation must reproduce tests/regression/golden/*.json
 * exactly. Run `make golden` only when a change is intended, and review the
 * diff of the JSON files.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { before, describe, it } from 'node:test';
import { all } from '../../scripts/scenarios.js';

const DIR = join(dirname(fileURLToPath(import.meta.url)), 'golden');
const NAMES = ['shaping', 'deadlines', 'coalescing_batching', 'consistency', 'ownership', 'scaling', 'capacity', 'load_test'];

describe('golden files', () => {
  let actual;
  before(async () => {
    actual = JSON.parse(JSON.stringify(await all()));
  });

  it('there is one golden file per scenario and no stray ones', () => {
    assert.deepEqual(readdirSync(DIR).filter((f) => f.endsWith('.json')).sort(), NAMES.map((n) => `${n}.json`).sort());
    assert.deepEqual(Object.keys(actual).sort(), [...NAMES].sort());
  });

  for (const name of NAMES) {
    it(`${name} matches its golden file`, () => {
      const expected = JSON.parse(readFileSync(join(DIR, `${name}.json`), 'utf8'));
      assert.deepEqual(actual[name], expected);
    });
  }
});
