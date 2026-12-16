// Regression: fixtures/regression/algorithms/graph.json (traversal orders, shortest paths, Kahn order).
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { dfs } from '../../algorithms/graphtraversal/dfs/dfs.js';
import { dijkstra } from '../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { topologicalSortKahn } from '../../algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js';

const fixture = loadFixture('algorithms/graph.json');

describe('fixture algorithms/graph.json traversal', () => {
  for (const c of fixture.traversal) {
    it(c.name, () => {
      assert.deepEqual(bfs(c.n, c.edges, c.directed, c.source), c.bfs);
      assert.deepEqual(dfs(c.n, c.edges, c.directed, c.source), c.dfs);
    });
  }
});

describe('fixture algorithms/graph.json shortest_path', () => {
  for (const c of fixture.shortest_path) {
    it(c.name, () => {
      assert.deepEqual(dijkstra(c.n, c.edges, c.directed, c.source), c.distances);
    });
  }
});

describe('fixture algorithms/graph.json topological', () => {
  for (const c of fixture.topological) {
    it(c.name, () => {
      assert.deepEqual(topologicalSortKahn(c.n, c.edges), c.order);
    });
  }
});
