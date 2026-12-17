// DS integration: segment tree and Fenwick tree agree with each other and with brute
// force on seeded random point updates and range queries.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { SegmentTree } from '../../datastructures/rangequery/segment-tree.js';
import { FenwickTree } from '../../datastructures/rangequery/fenwick-tree.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

describe('DS segment tree + Fenwick tree + brute force', () => {
  it('agree on every query after every random update', () => {
    const random = mulberry32(8080);
    for (const n of [1, 2, 5, 7, 11, 16, 33, 100]) {
      const values = randomInts(random, n, -1000, 1000);
      const segment = new SegmentTree(values);
      const fenwick = new FenwickTree(values);
      for (let step = 0; step < 300; step += 1) {
        const i = randomInt(random, 0, n - 1);
        if (random() < 0.5) {
          const value = randomInt(random, -1000, 1000);
          values[i] = value;
          segment.update(i, value);
          fenwick.update(i, value);
        } else {
          const delta = randomInt(random, -50, 50);
          values[i] += delta;
          segment.update(i, segment.get(i) + delta); // the segment tree only assigns
          fenwick.add(i, delta);
        }
        const l = randomInt(random, 0, n - 1);
        const r = randomInt(random, l, n - 1);
        const slice = values.slice(l, r + 1);
        const sum = slice.reduce((a, b) => a + b, 0);
        assert.equal(segment.rangeSum(l, r), sum);
        assert.equal(fenwick.rangeSum(l, r), sum);
        assert.equal(segment.rangeMin(l, r), Math.min(...slice));
        assert.equal(fenwick.prefixSum(r), values.slice(0, r + 1).reduce((a, b) => a + b, 0));
      }
      assert.deepEqual(segment.toList(), values);
      assert.deepEqual(fenwick.toList(), values);
    }
  });
});
