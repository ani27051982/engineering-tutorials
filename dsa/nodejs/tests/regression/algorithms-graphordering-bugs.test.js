// Named regression tests for GRAPH ORDERING bugs that are easy to reintroduce.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { topologicalSortKahn } from '../../algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js';
import { topologicalSortDfs } from '../../algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js';
import { kosaraju } from '../../algorithms/graphordering/kosaraju/kosaraju.js';
import { tarjan } from '../../algorithms/graphordering/tarjan/tarjan.js';

it('kahn_uses_stack_instead_of_fifo_queue', () => {
  // Broken version: a LIFO stack still gives a valid order, but not the specified FIFO one.
  assert.deepEqual(topologicalSortKahn(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]), [4, 5, 2, 0, 3, 1]);
});

it('topological_dfs_forgets_to_reverse_post_order', () => {
  // Broken version: returns the finish order itself, i.e. every edge pointing backwards.
  assert.deepEqual(topologicalSortDfs(3, [[0, 1], [1, 2]]), [0, 1, 2]);
  assert.deepEqual(topologicalSortDfs(3, []), [2, 1, 0]);
});

it('topological_dfs_misses_cycle_via_visited_flag_only', () => {
  // Broken version: a plain visited flag cannot see back edges, so cycles produce an "order".
  assert.deepEqual(topologicalSortDfs(4, [[0, 1], [2, 3], [3, 2]]), []);
  assert.deepEqual(topologicalSortDfs(2, [[0, 1], [1, 1]]), []);
});

it('tarjan_low_link_uses_vertices_not_on_stack', () => {
  // Broken version: lowers low[u] through a cross edge into a finished SCC and merges two SCCs.
  const edges = [[0, 1], [1, 0], [1, 2], [2, 3], [3, 2]];
  assert.deepEqual(tarjan(4, edges), [[0, 1], [2, 3]]);
  assert.deepEqual(tarjan(4, [[3, 2], [2, 3], [2, 1], [1, 0], [0, 1]]), [[0, 1], [2, 3]]);
});

it('kosaraju_second_pass_on_original_graph', () => {
  // Broken version: pass 2 follows the original edges and leaks into downstream SCCs.
  const edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]];
  assert.deepEqual(kosaraju(8, edges), [[0, 1, 2], [3, 4, 5], [6, 7]]);
});
