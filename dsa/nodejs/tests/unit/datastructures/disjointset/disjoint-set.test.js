// Unit tests for datastructures/disjointset: DisjointSet (union-find) in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DisjointSet } from '../../../../datastructures/disjointset/disjoint-set.js';

describe('DisjointSet', () => {
  it('starts as n singletons', () => {
    const sets = new DisjointSet(4);
    assert.equal(sets.count(), 4);
    assert.deepEqual(sets.groups(), [[0], [1], [2], [3]]);
    for (let x = 0; x < 4; x += 1) {
      assert.equal(sets.find(x), x);
      assert.equal(sets.sizeOf(x), 1);
    }
  });

  it('n = 0 is allowed; a negative or fractional n is not', () => {
    const empty = new DisjointSet(0);
    assert.equal(empty.count(), 0);
    assert.deepEqual(empty.groups(), []);
    assert.throws(() => new DisjointSet(-1), RangeError);
    assert.throws(() => new DisjointSet(1.5), RangeError);
  });

  it('union merges, connected sees it, sizes add up', () => {
    const sets = new DisjointSet(6);
    assert.equal(sets.union(0, 1), true);
    assert.equal(sets.union(2, 3), true);
    assert.equal(sets.union(1, 3), true);
    assert.equal(sets.connected(0, 2), true);
    assert.equal(sets.connected(0, 4), false);
    assert.equal(sets.sizeOf(3), 4);
    assert.equal(sets.count(), 3);
    assert.deepEqual(sets.groups(), [[0, 1, 2, 3], [4], [5]]);
  });

  it('groups are ordered by their smallest element', () => {
    const sets = new DisjointSet(5);
    sets.union(4, 0);
    sets.union(3, 1);
    assert.deepEqual(sets.groups(), [[0, 4], [1, 3], [2]]);
  });

  it('out-of-range elements throw RangeError and change nothing', () => {
    const sets = new DisjointSet(3);
    for (const op of [() => sets.find(3), () => sets.union(0, -1), () => sets.connected(5, 0), () => sets.sizeOf(-2)]) {
      assert.throws(op, RangeError);
    }
    assert.equal(sets.count(), 3);
  });

  it('a long chain of unions stays shallow (path compression) and correct', () => {
    const n = 100_000;
    const sets = new DisjointSet(n);
    for (let i = 1; i < n; i += 1) sets.union(i - 1, i);
    assert.equal(sets.count(), 1);
    assert.equal(sets.sizeOf(n - 1), n);
    const root = sets.find(0);
    for (let i = 0; i < n; i += 997) assert.equal(sets.find(i), root);
  });
});
