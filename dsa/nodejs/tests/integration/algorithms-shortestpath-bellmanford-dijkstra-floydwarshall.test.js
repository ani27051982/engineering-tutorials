// Integration: on non-negative graphs Bellman-Ford agrees with Dijkstra (null ↔ -1) and
// row s of Floyd-Warshall agrees with both; with negative weights Floyd-Warshall row s agrees
// with Bellman-Ford whenever there is no negative cycle; A* agrees with BFS/Dijkstra on grids.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { dijkstra } from '../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { bellmanFord } from '../../algorithms/shortestpath/bellmanford/bellman-ford.js';
import { floydWarshall } from '../../algorithms/shortestpath/floydwarshall/floyd-warshall.js';
import { astarGrid } from '../../algorithms/shortestpath/astar/astar.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { UNREACHABLE } from '../../algorithms/graphutil/adjacency.js';
import { mulberry32, randomInt } from '../helpers/random.js';
import { coreRandomEdges } from '../helpers/core-random-graph.js';
import { coreOutcome } from '../helpers/core-outcome.js';

describe('shortest-path algorithms agree', () => {
  const random = mulberry32(31);

  it('non-negative weights: Bellman-Ford == Dijkstra == Floyd-Warshall row s', () => {
    for (let round = 0; round < 60; round += 1) {
      const n = randomInt(random, 1, 10);
      const edges = coreRandomEdges(random, n, randomInt(random, 0, 20), 0, 20);
      const directed = round % 2 === 0;
      const matrix = floydWarshall(n, edges, directed);
      for (let s = 0; s < n; s += 1) {
        const viaDijkstra = dijkstra(n, edges, directed, s).map((d) => (d === UNREACHABLE ? null : d));
        assert.deepEqual(bellmanFord(n, edges, directed, s), viaDijkstra);
        assert.deepEqual(matrix[s], viaDijkstra);
      }
    }
  });

  it('negative weights (directed): Floyd-Warshall row s == Bellman-Ford when there is no negative cycle', () => {
    let compared = 0;
    for (let round = 0; round < 150; round += 1) {
      const n = randomInt(random, 1, 7);
      const edges = coreRandomEdges(random, n, randomInt(random, 0, 10), -3, 10);
      const matrix = coreOutcome(() => floydWarshall(n, edges, true));
      for (let s = 0; s < n; s += 1) {
        const row = coreOutcome(() => bellmanFord(n, edges, true, s));
        if (matrix === 'error') {
          // Some negative cycle exists; Bellman-Ford fails only from sources that reach it.
          continue;
        }
        // No negative cycle anywhere: Bellman-Ford must succeed and match the matrix row.
        assert.deepEqual(row, matrix[s]);
        compared += 1;
      }
    }
    assert.ok(compared > 100, `enough rows without negative cycles were compared (${compared})`);
  });

  it('A* path length equals the unit-weight shortest distance on random grids', () => {
    for (let round = 0; round < 40; round += 1) {
      const rows = randomInt(random, 1, 7);
      const cols = randomInt(random, 1, 7);
      const grid = Array.from({ length: rows }, () => Array.from({ length: cols }, () => (random() < 0.3 ? '#' : '.')).join(''));
      // The same grid as a plain graph: vertex r*cols+c, an edge between open neighbours.
      const edges = [];
      for (let r = 0; r < rows; r += 1) {
        for (let c = 0; c < cols; c += 1) {
          if (grid[r][c] !== '.') continue;
          if (r + 1 < rows && grid[r + 1][c] === '.') edges.push([r * cols + c, (r + 1) * cols + c]);
          if (c + 1 < cols && grid[r][c + 1] === '.') edges.push([r * cols + c, r * cols + c + 1]);
        }
      }
      const start = [randomInt(random, 0, rows - 1), randomInt(random, 0, cols - 1)];
      const goal = [randomInt(random, 0, rows - 1), randomInt(random, 0, cols - 1)];
      const startId = start[0] * cols + start[1];
      const goalId = goal[0] * cols + goal[1];
      let expected = -1;
      if (grid[start[0]][start[1]] === '.' && grid[goal[0]][goal[1]] === '.') {
        // BFS decides reachability; with unit weights Dijkstra's distance is the hop count.
        const reachable = bfs(rows * cols, edges, false, startId).includes(goalId);
        expected = reachable ? dijkstra(rows * cols, edges, false, startId)[goalId] : -1;
      }
      assert.equal(astarGrid(grid, start, goal), expected, JSON.stringify({ grid, start, goal }));
    }
  });
});
