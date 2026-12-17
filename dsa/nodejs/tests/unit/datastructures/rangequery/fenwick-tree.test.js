// Unit tests for datastructures/rangequery: FenwickTree in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { FenwickTree } from '../../../../datastructures/rangequery/fenwick-tree.js';

describe('FenwickTree', () => {
  it('an empty tree rejects every query', () => {
    const tree = new FenwickTree([]);
    assert.equal(tree.size(), 0);
    assert.deepEqual(tree.toList(), []);
    assert.throws(() => tree.prefixSum(0), RangeError);
    assert.throws(() => tree.rangeSum(0, 0), RangeError);
    assert.throws(() => tree.add(0, 1), RangeError);
    assert.throws(() => tree.update(0, 1), RangeError);
    assert.throws(() => tree.get(0), RangeError);
  });

  it('prefix sums are inclusive and range sums use prefix differences', () => {
    const tree = new FenwickTree([3, 1, 4, 1, 5, 9, 2, 6]);
    assert.deepEqual([0, 1, 2, 3, 4, 5, 6, 7].map((i) => tree.prefixSum(i)), [3, 4, 8, 9, 14, 23, 25, 31]);
    assert.equal(tree.rangeSum(0, 7), 31);
    assert.equal(tree.rangeSum(2, 5), 19);
    assert.equal(tree.rangeSum(7, 7), 6);
  });

  it('add increments, update assigns (as add of the difference)', () => {
    const tree = new FenwickTree([1, 2, 3, 4, 5]);
    tree.add(2, 10);
    assert.equal(tree.get(2), 13);
    assert.equal(tree.rangeSum(0, 4), 25);
    tree.update(2, 0);
    tree.update(2, 0);
    assert.equal(tree.get(2), 0);
    assert.equal(tree.prefixSum(4), 12);
    tree.add(0, -1);
    assert.deepEqual(tree.toList(), [0, 2, 0, 4, 5]);
  });

  it('rejects bad indices and ranges without changing anything', () => {
    const tree = new FenwickTree([1, 2]);
    assert.throws(() => tree.prefixSum(2), RangeError);
    assert.throws(() => tree.prefixSum(-1), RangeError);
    assert.throws(() => tree.rangeSum(1, 0), RangeError);
    assert.throws(() => tree.add(0, 0.5), RangeError);
    assert.throws(() => tree.update(5, 1), RangeError);
    assert.deepEqual(tree.toList(), [1, 2]);
  });

  it('the O(n) build agrees with building by repeated add', () => {
    const values = Array.from({ length: 37 }, (_, i) => ((i * 13) % 11) - 5);
    const built = new FenwickTree(values);
    const added = new FenwickTree(new Array(values.length).fill(0));
    values.forEach((v, i) => added.add(i, v));
    for (let i = 0; i < values.length; i += 1) assert.equal(built.prefixSum(i), added.prefixSum(i));
  });
});
