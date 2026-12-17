// Regression: fixtures/regression/algorithms/greedy.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { activitySelection } from '../../algorithms/greedy/activityselection/activity-selection.js';
import { fractionalKnapsack } from '../../algorithms/greedy/fractionalknapsack/fractional-knapsack.js';
import { huffmanCodes, huffmanTotalBits } from '../../algorithms/greedy/huffmancoding/huffman-coding.js';
import { jobSequencing } from '../../algorithms/greedy/jobsequencing/job-sequencing.js';

const fixture = loadFixture('algorithms/greedy.json');

/**
 * Runs `fn`, turning the lesson's documented error (RangeError) into the fixture value "error".
 * Anything else is a real bug and is re-thrown.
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

describe('fixture algorithms/greedy.json', () => {
  it('has every key', () => {
    for (const key of ['activity_selection', 'fractional_knapsack', 'huffman', 'job_sequencing']) {
      assert.ok(fixture[key].length > 0, key);
    }
  });
  for (const c of fixture.activity_selection) {
    it(`activity_selection: ${c.name}`, () => assert.deepEqual(outcome(() => activitySelection(c.activities)), c.expected));
  }
  for (const c of fixture.fractional_knapsack) {
    it(`fractional_knapsack: ${c.name}`, () => {
      const actual = outcome(() => fractionalKnapsack(c.weights, c.values, c.capacity));
      if (c.expected === 'error') assert.equal(actual, 'error');
      else assert.ok(Math.abs(/** @type {number} */ (actual) - c.expected) <= 1e-6, `${actual} vs ${c.expected}`);
    });
  }
  for (const c of fixture.huffman) {
    it(`huffman: ${c.name}`, () => {
      assert.deepEqual(outcome(() => huffmanCodes(c.frequencies)), c.codes);
      assert.deepEqual(outcome(() => huffmanTotalBits(c.frequencies)), c.total_bits);
    });
  }
  for (const c of fixture.job_sequencing) {
    it(`job_sequencing: ${c.name}`, () => assert.deepEqual(outcome(() => jobSequencing(c.jobs)), c.expected));
  }
});
