// Regression: fixtures/regression/algorithms/slidingwindow.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { maxSumSubarray } from '../../algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js';
import { longestSubstringWithoutRepeats } from '../../algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats.js';
import { minimumWindowSubstring } from '../../algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring.js';

const fixture = loadFixture('algorithms/slidingwindow.json');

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

describe('fixture algorithms/slidingwindow.json', () => {
  it('has every key', () => {
    for (const key of ['max_sum_subarray', 'longest_substring_without_repeats', 'minimum_window_substring']) {
      assert.ok(fixture[key].length > 0, key);
    }
  });
  for (const c of fixture.max_sum_subarray) {
    it(`max_sum_subarray: ${c.name}`, () => assert.deepEqual(outcome(() => maxSumSubarray(c.array, c.k)), c.expected));
  }
  for (const c of fixture.longest_substring_without_repeats) {
    it(`longest_substring_without_repeats(${JSON.stringify(c.text)})`, () => {
      const result = longestSubstringWithoutRepeats(c.text);
      assert.equal(result, c.substring);
      assert.equal(result.length, c.length);
    });
  }
  for (const c of fixture.minimum_window_substring) {
    it(`minimum_window_substring(${JSON.stringify(c.s)}, ${JSON.stringify(c.t)})`, () => {
      assert.equal(minimumWindowSubstring(c.s, c.t), c.expected);
    });
  }
});
