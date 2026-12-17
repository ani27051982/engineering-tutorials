// Unit tests for algorithms/minimumspanningtree/prim.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { prim } from '../../../../../algorithms/minimumspanningtree/prim/prim.js';
import { normaliseEdges } from '../../../../../algorithms/graphutil/groups.js';
import { coreIsForest } from '../../../../helpers/core-outcome.js';

/** @param {number[][]} edges */
const total = (edges) => edges.reduce((sum, [, , w]) => sum + w, 0);

describe('prim', () => {
  it('grows the classic MST from vertex 0 (u already in the tree)', () => {
    const edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]];
    const tree = prim(5, edges);
    assert.deepEqual(tree, [[0, 1, 2], [1, 2, 3], [1, 4, 5], [0, 3, 6]]);
    assert.deepEqual(normaliseEdges(tree), [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 4, 5]]);
  });
  it('takes a cheaper edge found later instead of the first one seen', () => {
    assert.deepEqual(prim(3, [[0, 1, 4], [1, 2, 1], [0, 2, 2]]), [[0, 2, 2], [2, 1, 1]]);
  });
  it('restarts from the smallest vertex outside the forest', () => {
    const forest = prim(5, [[3, 4, 1], [0, 1, 2]]);
    assert.deepEqual(forest, [[0, 1, 2], [3, 4, 1]]);
  });
  it('never takes a self-loop and skips stale heap entries', () => {
    const tree = prim(3, [[0, 0, -5], [0, 1, 5], [0, 2, 1], [2, 1, 1], [0, 1, 4]]);
    assert.equal(total(tree), 2);
    assert.equal(tree.length, 2);
    assert.ok(coreIsForest(3, tree));
  });
  it('handles weight 1 by default, negative weights and the empty graph', () => {
    assert.deepEqual(prim(2, [[1, 0]]), [[0, 1, 1]]);
    assert.equal(total(prim(3, [[0, 1, -1], [1, 2, -2], [0, 2, 0]])), -3);
    assert.deepEqual(prim(0, []), []);
    assert.deepEqual(prim(1, []), []);
  });
  it('rejects bad input', () => {
    assert.throws(() => prim(2, [[0, 2]]), RangeError);
    assert.throws(() => prim(0.5, []), RangeError);
  });
});
