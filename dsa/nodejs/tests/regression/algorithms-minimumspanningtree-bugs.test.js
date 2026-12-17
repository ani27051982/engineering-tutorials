// Named regression tests for MINIMUM SPANNING TREE bugs that are easy to reintroduce.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { kruskal } from '../../algorithms/minimumspanningtree/kruskal/kruskal.js';
import { prim } from '../../algorithms/minimumspanningtree/prim/prim.js';
import { coreIsForest } from '../helpers/core-outcome.js';

/** @param {number[][]} edges @returns {number} */
const total = (edges) => edges.reduce((sum, [, , w]) => sum + w, 0);

it('kruskal_unstable_sort_on_ties', () => {
  // Broken version: an unstable sort may accept the equal-weight edges in another order.
  const edges = [[2, 3, 1], [0, 1, 1], [1, 2, 1], [3, 0, 1]];
  assert.deepEqual(kruskal(4, edges), [[2, 3, 1], [0, 1, 1], [1, 2, 1]]);
});

it('prim_only_spans_component_of_vertex_zero', () => {
  // Broken version: never restarts, so the second component is dropped.
  const forest = prim(5, [[0, 1, 2], [3, 4, 7], [2, 3, 1]]);
  assert.equal(forest.length, 3);
  assert.equal(total(forest), 10);
});

it('mst_accepts_negative_self_loop', () => {
  // Broken version: a self-loop with a negative weight looks like the cheapest edge to take.
  assert.deepEqual(kruskal(2, [[0, 0, -5], [0, 1, 3]]), [[0, 1, 3]]);
  assert.deepEqual(prim(2, [[0, 0, -5], [0, 1, 3]]), [[0, 1, 3]]);
});

it('prim_without_stale_entry_check_adds_vertex_twice', () => {
  // Broken version: pops 0-1 (5) after 1 joined via 0-2-1, adding vertex 1 a second time.
  const edges = [[0, 1, 5], [0, 2, 1], [2, 1, 1], [0, 1, 4]];
  const tree = prim(3, edges);
  assert.equal(tree.length, 2);
  assert.equal(total(tree), 2);
  assert.ok(coreIsForest(3, tree));
});
