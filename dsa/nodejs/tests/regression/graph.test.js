// Regression: fixtures/regression/graph.json (traversal orders, shortest paths, Kahn order).
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { Graph } from '../../algorithms/graph/graph.js';

const fixture = loadFixture('graph');

describe('fixture graph.json traversal', () => {
  for (const c of fixture.traversal) {
    it(c.name, () => {
      const g = Graph.fromEdges(c.n, c.edges, c.directed);
      assert.deepEqual(g.bfs(c.source), c.bfs);
      assert.deepEqual(g.dfs(c.source), c.dfs);
    });
  }
});

describe('fixture graph.json shortest_path', () => {
  for (const c of fixture.shortest_path) {
    it(c.name, () => {
      assert.deepEqual(Graph.fromEdges(c.n, c.edges, c.directed).dijkstra(c.source), c.distances);
    });
  }
});

describe('fixture graph.json topological', () => {
  for (const c of fixture.topological) {
    it(c.name, () => {
      assert.deepEqual(Graph.fromEdges(c.n, c.edges, true).topologicalSort(), c.order);
    });
  }
});
