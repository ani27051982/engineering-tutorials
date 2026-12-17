// Named regression tests for SHORTEST PATH bugs that are easy to reintroduce.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { dijkstra } from '../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { bellmanFord, NegativeCycleError } from '../../algorithms/shortestpath/bellmanford/bellman-ford.js';
import { floydWarshall } from '../../algorithms/shortestpath/floydwarshall/floyd-warshall.js';
import { astarGrid } from '../../algorithms/shortestpath/astar/astar.js';

it('dijkstra_distance_overflow_32_bit', () => {
  // Broken version (typed languages): 32-bit distances wrap around past 2^31 - 1.
  assert.deepEqual(dijkstra(3, [[0, 1, 3_000_000_000], [1, 2, 3_000_000_000]], true, 0), [0, 3e9, 6e9]);
});

it('dijkstra_accepts_negative_weights', () => {
  // Broken version: runs anyway and returns a wrong distance (settled vertices are not final).
  assert.throws(() => dijkstra(3, [[0, 1, 1], [0, 2, 5], [2, 1, -10]], true, 0), RangeError);
});

it('bellman_ford_relaxes_from_unreachable_vertex', () => {
  // Broken version: relaxes from an unreachable tail and "finds" the unreachable negative cycle 1↔2.
  assert.deepEqual(bellmanFord(3, [[1, 2, -1], [2, 1, -1]], true, 0), [0, null, null]);
});

it('bellman_ford_single_pass', () => {
  // Broken version: one relaxation round; edges listed from the far end need n - 1 rounds.
  assert.deepEqual(bellmanFord(4, [[2, 3, 1], [1, 2, 1], [0, 1, 1]], true, 0), [0, 1, 2, 3]);
});

it('bellman_ford_undirected_negative_edge_not_reported', () => {
  // Broken version: adds only u→v for an undirected edge, missing the 2-cycle u→v→u.
  assert.throws(() => bellmanFord(2, [[0, 1, -1]], false, 0), NegativeCycleError);
});

it('floyd_warshall_k_loop_not_outermost', () => {
  // Broken version: i outermost; d[0][3] stays 10 instead of 0→1→2→3 = 9.
  const d = floydWarshall(4, [[0, 1, 5], [0, 3, 10], [1, 2, 3], [2, 3, 1]], true);
  assert.deepEqual(d[0], [0, 5, 8, 9]);
  // Chain listed backwards: d[3][0] needs d[3][1] (via k = 2), which an inner k loop has not built yet.
  assert.deepEqual(floydWarshall(4, [[3, 2, 1], [2, 1, 1], [1, 0, 1]], true)[3], [3, 2, 1, 0]);
});

it('astar_inadmissible_heuristic_or_closed_too_early', () => {
  // Broken version: closes cells when pushed (or returns when the goal is pushed), giving long paths.
  const grid = [
    '.....',
    '.###.',
    '...#.',
    '.#.#.',
    '.#...',
  ];
  assert.equal(astarGrid(grid, [2, 2], [4, 4]), 4);
  assert.equal(astarGrid(['.'.repeat(30)], [0, 0], [0, 29]), 29);
});
