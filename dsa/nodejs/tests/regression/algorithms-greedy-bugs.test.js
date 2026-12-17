// Named regression tests for the greedy lessons. The test name says which bug; the comment says
// what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { activitySelection } from '../../algorithms/greedy/activityselection/activity-selection.js';
import { fractionalKnapsack } from '../../algorithms/greedy/fractionalknapsack/fractional-knapsack.js';
import { huffmanCodes } from '../../algorithms/greedy/huffmancoding/huffman-coding.js';
import { jobSequencing } from '../../algorithms/greedy/jobsequencing/job-sequencing.js';

it('activitySelection sorts by finish time, not start time', () => {
  // Broken version: by start time it takes [0, 10] first and then nothing else fits.
  assert.deepEqual(activitySelection([[0, 10], [1, 2], [3, 4], [5, 6]]), [1, 2, 3]);
});

it('activitySelection treats touching activities as compatible', () => {
  // Broken version: strict `>` rejected [3, 5] after [1, 3].
  assert.deepEqual(activitySelection([[1, 3], [3, 5], [5, 7]]), [0, 1, 2]);
});

it('activitySelection returns original indices with the (finish, start, index) tie-break', () => {
  // Broken versions: indices into the sorted list ([0, 1]) or an unstable order.
  assert.deepEqual(activitySelection([[1, 3], [0, 3], [3, 3], [2, 3]]), [1, 2]);
});

it('fractionalKnapsack does not truncate the fraction (thirds)', () => {
  // Broken version: integer division of 10 * 1 / 3 gave 3.
  assert.ok(Math.abs(fractionalKnapsack([3], [10], 1) - 10 / 3) <= 1e-9);
});

it('fractionalKnapsack orders by value/weight ratio, not by value', () => {
  // Broken version: by value it fills the room with 20/50 of the 100-value item: 40 instead of 120.
  assert.equal(fractionalKnapsack([50, 10, 10], [100, 70, 50], 20), 120);
});

it('huffmanCodes breaks frequency ties by creation number (leaf vs merged node)', () => {
  // Broken version: a heap keyed by frequency only may pop the merged (a+b) node before leaf c.
  assert.deepEqual(huffmanCodes([['a', 1], ['b', 1], ['c', 2]]), [['a', '10'], ['b', '11'], ['c', '0']]);
});

it('huffmanCodes gives a lone symbol the code "0", not ""', () => {
  assert.deepEqual(huffmanCodes([['z', 5]]), [['z', '0']]);
});

it('jobSequencing uses the LATEST free slot', () => {
  // Broken version: earliest free slot puts a (deadline 2) in slot 1, so b (deadline 1) is lost.
  assert.deepEqual(jobSequencing([['a', 2, 100], ['b', 1, 50]]), { profit: 150, count: 2, schedule: ['b', 'a'] });
});

it('jobSequencing maps deadline 1 to slot 1 (1-based slots)', () => {
  // Broken version: 0-based slots with `t >= 1` left deadline-1 jobs nowhere to go.
  assert.deepEqual(jobSequencing([['x', 1, 7]]), { profit: 7, count: 1, schedule: ['x'] });
});
