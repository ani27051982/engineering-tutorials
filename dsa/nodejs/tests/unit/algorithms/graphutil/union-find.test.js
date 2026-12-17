// Unit tests for algorithms/graphutil/union-find (support code for Kruskal).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { UnionFind } from '../../../../algorithms/graphutil/union-find.js';

describe('UnionFind', () => {
  it('starts with n singleton sets', () => {
    const sets = new UnionFind(4);
    assert.equal(sets.setCount(), 4);
    for (let i = 0; i < 4; i += 1) assert.equal(sets.find(i), i);
  });
  it('union merges two sets once and reports whether it merged', () => {
    const sets = new UnionFind(4);
    assert.equal(sets.union(0, 1), true);
    assert.equal(sets.union(1, 0), false);
    assert.equal(sets.union(2, 2), false);
    assert.ok(sets.connected(0, 1));
    assert.ok(!sets.connected(0, 2));
    assert.equal(sets.setCount(), 3);
  });
  it('is transitive across long chains', () => {
    const n = 2000;
    const sets = new UnionFind(n);
    for (let i = 1; i < n; i += 1) sets.union(i - 1, i);
    assert.ok(sets.connected(0, n - 1));
    assert.equal(sets.setCount(), 1);
  });
  it('allows zero elements and rejects invalid sizes and elements', () => {
    assert.equal(new UnionFind(0).setCount(), 0);
    assert.throws(() => new UnionFind(-1), RangeError);
    assert.throws(() => new UnionFind(2).find(2), RangeError);
    assert.throws(() => new UnionFind(2).union(0, -1), RangeError);
  });
});
