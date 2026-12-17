// Named regression tests for GRAPH TRAVERSAL bugs that are easy to reintroduce.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { dfs } from '../../algorithms/graphtraversal/dfs/dfs.js';
import { hasCycle } from '../../algorithms/graphtraversal/cycledetection/has-cycle.js';
import { isBipartite, bipartiteColoring } from '../../algorithms/graphtraversal/bipartitecheck/bipartite-check.js';

it('bfs_marks_seen_on_dequeue', () => {
  // Broken version: marks a vertex when dequeued, so a vertex queued twice is visited twice.
  assert.deepEqual(bfs(3, [[0, 1], [0, 2], [1, 2]], false, 0), [0, 1, 2]);
  assert.deepEqual(bfs(2, [[0, 0], [0, 1], [0, 1]], false, 0), [0, 1]);
});

it('iterative_dfs_visits_neighbours_in_reverse', () => {
  // Broken version: pushes neighbours on a stack in adjacency order, so the LAST one is explored first.
  assert.deepEqual(dfs(4, [[0, 1], [0, 2], [1, 3]], true, 0), [0, 1, 3, 2]);
});

it('undirected_cycle_check_counts_parent_edge', () => {
  // Broken version: walking back along the edge you arrived by looks like a 2-cycle.
  assert.equal(hasCycle(2, [[0, 1]], false), false);
  assert.equal(hasCycle(4, [[0, 1], [1, 2], [1, 3]], false), false);
});

it('undirected_cycle_check_skips_parallel_edge', () => {
  // Broken version: skips every edge back to the parent VERTEX, missing the 2-cycle of parallel edges.
  assert.equal(hasCycle(2, [[0, 1], [1, 0]], false), true);
});

it('directed_cycle_check_uses_visited_not_on_stack', () => {
  // Broken version: any visited vertex counts as a cycle, so a diamond or a cross edge "cycles".
  assert.equal(hasCycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], true), false);
  assert.equal(hasCycle(3, [[1, 0], [2, 0]], true), false);
});

it('cycle_check_only_from_vertex_zero', () => {
  // Broken version: starts DFS at vertex 0 only.
  assert.equal(hasCycle(3, [[0, 1], [2, 2]], true), true);
  assert.equal(hasCycle(5, [[0, 1], [2, 3], [3, 4], [4, 2]], false), true);
});

it('bipartite_check_ignores_other_components', () => {
  // Broken version: colours only the component of vertex 0.
  assert.equal(isBipartite(5, [[0, 1], [2, 3], [3, 4], [4, 2]]), false);
  assert.deepEqual(bipartiteColoring(5, [[0, 1], [2, 3], [3, 4], [4, 2]]), []);
});
