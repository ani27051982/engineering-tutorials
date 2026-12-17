// Unit tests for datastructures/rangequery: SegmentTree in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { SegmentTree } from '../../../../datastructures/rangequery/segment-tree.js';
import { mulberry32, randomInt, randomInts } from '../../../helpers/random.js';

describe('SegmentTree', () => {
  it('an empty tree has size 0 and rejects every query', () => {
    const tree = new SegmentTree([]);
    assert.equal(tree.size(), 0);
    assert.deepEqual(tree.toList(), []);
    assert.throws(() => tree.rangeSum(0, 0), RangeError);
    assert.throws(() => tree.rangeMin(0, 0), RangeError);
    assert.throws(() => tree.get(0), RangeError);
    assert.throws(() => tree.update(0, 1), RangeError);
    assert.equal(new SegmentTree().size(), 0);
  });

  it('answers sum and min over inclusive ranges', () => {
    const tree = new SegmentTree([5, -2, 7, 1, 3]);
    assert.equal(tree.rangeSum(0, 4), 14);
    assert.equal(tree.rangeSum(1, 3), 6);
    assert.equal(tree.rangeSum(2, 2), 7);
    assert.equal(tree.rangeMin(0, 4), -2);
    assert.equal(tree.rangeMin(2, 4), 1);
  });

  it('update assigns and later queries see it', () => {
    const tree = new SegmentTree([4, 4, 4]);
    tree.update(1, -6);
    assert.deepEqual(tree.toList(), [4, -6, 4]);
    assert.equal(tree.rangeSum(0, 2), 2);
    assert.equal(tree.rangeMin(0, 2), -6);
    tree.update(1, 10);
    assert.equal(tree.rangeMin(0, 2), 4);
    assert.equal(tree.get(1), 10);
  });

  it('rejects bad ranges and indices without changing anything', () => {
    const tree = new SegmentTree([1, 2, 3]);
    for (const [l, r] of [[2, 1], [-1, 1], [0, 3]]) {
      assert.throws(() => tree.rangeSum(l, r), RangeError);
      assert.throws(() => tree.rangeMin(l, r), RangeError);
    }
    assert.throws(() => tree.update(3, 0), RangeError);
    assert.throws(() => tree.update(0, 1.5), RangeError);
    assert.deepEqual(tree.toList(), [1, 2, 3]);
  });

  it('copies its input array', () => {
    const input = [1, 2, 3];
    const tree = new SegmentTree(input);
    input[0] = 100;
    tree.update(1, 0);
    assert.deepEqual(input, [100, 2, 3]);
    assert.equal(tree.rangeSum(0, 2), 4);
  });

  it('matches brute force under seeded random updates', () => {
    const random = mulberry32(31);
    for (const n of [1, 2, 3, 13, 64]) {
      const values = randomInts(random, n, -50, 50);
      const tree = new SegmentTree(values);
      for (let step = 0; step < 200; step += 1) {
        const i = randomInt(random, 0, n - 1);
        const v = randomInt(random, -50, 50);
        values[i] = v;
        tree.update(i, v);
        const l = randomInt(random, 0, n - 1);
        const r = randomInt(random, l, n - 1);
        const slice = values.slice(l, r + 1);
        assert.equal(tree.rangeSum(l, r), slice.reduce((a, b) => a + b, 0));
        assert.equal(tree.rangeMin(l, r), Math.min(...slice));
      }
    }
  });
});
