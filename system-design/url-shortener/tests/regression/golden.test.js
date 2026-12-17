/**
 * Golden-file regression: every scenario in scripts/scenarios.js must still
 * produce exactly what is stored in tests/regression/golden. If a change is
 * intended, run `make golden` and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { describe, it } from 'node:test';
import { all } from '../../scripts/scenarios.js';

const golden = await all();

describe('golden files', () => {
  for (const [name, value] of Object.entries(golden)) {
    it(`${name}.json is unchanged`, async () => {
      const raw = await readFile(new URL(`./golden/${name}.json`, import.meta.url), 'utf8');
      // Round-trip through JSON so both sides have identical types.
      assert.deepEqual(JSON.parse(JSON.stringify(value)), JSON.parse(raw));
    });
  }
});
