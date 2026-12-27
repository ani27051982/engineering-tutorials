// Named regression tests for the segment tree and Fenwick tree (contract section 11).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { SegmentTree } from '../../datastructures/rangequery/segment-tree.js';
import { FenwickTree } from '../../datastructures/rangequery/fenwick-tree.js';

describe('DS range queries: known bugs', () => {
  it('segment_tree_update_is_assignment_not_increment', () => {
    // Broken version: update adds the value to the leaf, so updating twice double counts.
    const tree = new SegmentTree([1, 2, 3]);
    tree.update(1, 10);
    tree.update(1, 10);
    assert.equal(tree.get(1), 10);
    assert.equal(tree.rangeSum(0, 2), 14);
    assert.equal(tree.rangeMin(1, 2), 3);
  });

  it('fenwick_prefix_sum_is_inclusive', () => {
    // Broken version: prefixSum(i) queries 1-based position i, which drops a[i].
    const tree = new FenwickTree([5, 1, 4]);
    assert.equal(tree.prefixSum(0), 5);
    assert.equal(tree.prefixSum(2), 10);
    assert.equal(tree.rangeSum(1, 1), 1);
  });

  it('fenwick_update_delta_needs_64_bits', () => {
    // Broken version: value - a[i] in 32 bits (`| 0`) wraps from -2e9 to 2e9 and breaks every sum.
    const tree = new FenwickTree([-2_000_000_000, 1]);
    tree.update(0, 2_000_000_000);
    assert.equal(tree.prefixSum(0), 2_000_000_000);
    assert.equal(tree.rangeSum(0, 1), 2_000_000_001);
  });

  it('range_query_non_power_of_two_length', () => {
    // Broken version: a tree sized 2n (or rounded to the next power of two wrongly) misses
    // leaves when n is not a power of two.
    for (const n of [7, 11]) {
      const values = Array.from({ length: n }, (_, i) => (i * 7) % 5 - 2);
      const segment = new SegmentTree(values);
      const fenwick = new FenwickTree(values);
      for (let l = 0; l < n; l += 1) {
        for (let r = l; r < n; r += 1) {
          const slice = values.slice(l, r + 1);
          const sum = slice.reduce((a, b) => a + b, 0);
          assert.equal(segment.rangeSum(l, r), sum);
          assert.equal(segment.rangeMin(l, r), Math.min(...slice));
          assert.equal(fenwick.rangeSum(l, r), sum);
        }
      }
    }
  });
});
