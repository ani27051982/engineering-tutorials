// Regression: fixtures/regression/algorithms/bitmanipulation.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { countSetBits } from '../../algorithms/bitmanipulation/countsetbits/count-set-bits.js';
import { isPowerOfTwo } from '../../algorithms/bitmanipulation/poweroftwo/power-of-two.js';
import { singleNumber } from '../../algorithms/bitmanipulation/singlenumber/single-number.js';
import { bitmaskSubsets } from '../../algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js';

const fixture = loadFixture('algorithms/bitmanipulation.json');

/**
 * Runs `fn`, turning the lesson's documented error (RangeError) into the fixture value "error".
 * @param {() => unknown} fn
 * @returns {unknown}
 */
function outcome(fn) {
  try {
    return fn();
  } catch (error) {
    if (error instanceof RangeError) return 'error';
    throw error;
  }
}

describe('fixture algorithms/bitmanipulation.json', () => {
  it('has every key', () => {
    for (const key of ['count_set_bits', 'is_power_of_two', 'single_number', 'bitmask_subsets']) assert.ok(fixture[key].length > 0, key);
  });
  for (const c of fixture.count_set_bits) {
    it(`count_set_bits(${c.n})`, () => assert.deepEqual(outcome(() => countSetBits(c.n)), c.expected));
  }
  for (const c of fixture.is_power_of_two) {
    it(`is_power_of_two(${c.n})`, () => assert.equal(isPowerOfTwo(c.n), c.expected));
  }
  for (const c of fixture.single_number) {
    it(`single_number(${JSON.stringify(c.array)})`, () => assert.deepEqual(outcome(() => singleNumber(c.array)), c.expected));
  }
  for (const c of fixture.bitmask_subsets) {
    it(`bitmask_subsets of ${c.items.length} items`, () => assert.deepEqual(outcome(() => bitmaskSubsets(c.items)), c.expected));
  }
});
