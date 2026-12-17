// Unit tests for algorithms/graphtraversal/cycledetection.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { hasCycle } from '../../../../../algorithms/graphtraversal/cycledetection/has-cycle.js';

describe('hasCycle (directed)', () => {
  it('finds triangles, two-cycles and self-loops', () => {
    assert.equal(hasCycle(3, [[0, 1], [1, 2], [2, 0]], true), true);
    assert.equal(hasCycle(2, [[0, 1], [1, 0]], true), true);
    assert.equal(hasCycle(1, [[0, 0]], true), true);
  });
  it('does not mistake a diamond or a cross edge for a cycle', () => {
    assert.equal(hasCycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], true), false);
    assert.equal(hasCycle(3, [[0, 1], [2, 1]], true), false);
  });
  it('finds a cycle not reachable from vertex 0', () => {
    assert.equal(hasCycle(4, [[0, 1], [2, 3], [3, 2]], true), true);
  });
  it('ignores weights', () => assert.equal(hasCycle(2, [[0, 1, -7]], true), false));
});

describe('hasCycle (undirected)', () => {
  it('a single edge or a tree is acyclic', () => {
    assert.equal(hasCycle(2, [[0, 1]], false), false);
    assert.equal(hasCycle(5, [[0, 1], [0, 2], [1, 3], [1, 4]], false), false);
  });
  it('parallel edges and self-loops are cycles', () => {
    assert.equal(hasCycle(2, [[0, 1], [0, 1]], false), true);
    assert.equal(hasCycle(1, [[0, 0]], false), true);
  });
  it('finds a cycle in the second component', () => {
    assert.equal(hasCycle(5, [[0, 1], [2, 3], [3, 4], [4, 2]], false), true);
  });
});

describe('hasCycle validation', () => {
  it('handles the empty graph and isolated vertices', () => {
    assert.equal(hasCycle(0, [], true), false);
    assert.equal(hasCycle(3, [], false), false);
  });
  it('rejects bad vertex counts and endpoints', () => {
    assert.throws(() => hasCycle(-1, [], true), RangeError);
    assert.throws(() => hasCycle(2, [[0, 2]], false), RangeError);
    assert.throws(() => hasCycle(2, [[-1, 0]], true), RangeError);
  });
});
