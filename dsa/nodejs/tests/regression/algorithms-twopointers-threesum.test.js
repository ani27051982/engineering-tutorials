// Regression: the NEW key three_sum of fixtures/regression/algorithms/twopointers.json.
// The original keys stay in algorithms-twopointers.test.js.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { threeSum } from '../../algorithms/twopointers/threesum/three-sum.js';

const fixture = loadFixture('algorithms/twopointers.json');

describe('fixture algorithms/twopointers.json (three_sum)', () => {
  it('has cases', () => assert.ok(fixture.three_sum.length > 0));
  for (const c of fixture.three_sum) {
    it(`three_sum: ${c.name}`, () => {
      const before = [...c.array];
      assert.deepEqual(threeSum(c.array, c.target), c.expected);
      assert.deepEqual(c.array, before, 'input must not be mutated');
    });
  }
});
