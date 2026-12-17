// Regression: fixtures/regression/algorithms/shortestpath.json
// (Dijkstra, Bellman-Ford, Floyd-Warshall, A* on a grid).
// Replaces the shortest_path part of the old algorithms-graph.test.js.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreOutcome } from '../helpers/core-outcome.js';
import { dijkstra } from '../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { bellmanFord } from '../../algorithms/shortestpath/bellmanford/bellman-ford.js';
import { floydWarshall } from '../../algorithms/shortestpath/floydwarshall/floyd-warshall.js';
import { astarGrid } from '../../algorithms/shortestpath/astar/astar.js';

const fixture = loadFixture('algorithms/shortestpath.json');

describe('fixture algorithms/shortestpath.json dijkstra', () => {
  for (const c of fixture.dijkstra) {
    it(c.name, () => assert.deepEqual(coreOutcome(() => dijkstra(c.n, c.edges, c.directed, c.source)), c.distances));
  }
});

describe('fixture algorithms/shortestpath.json bellman_ford', () => {
  for (const c of fixture.bellman_ford) {
    it(c.name, () => assert.deepEqual(coreOutcome(() => bellmanFord(c.n, c.edges, c.directed, c.source)), c.distances));
  }
});

describe('fixture algorithms/shortestpath.json floyd_warshall', () => {
  for (const c of fixture.floyd_warshall) {
    it(c.name, () => assert.deepEqual(coreOutcome(() => floydWarshall(c.n, c.edges, c.directed)), c.expected));
  }
});

describe('fixture algorithms/shortestpath.json astar', () => {
  for (const c of fixture.astar) {
    it(c.name, () => assert.equal(coreOutcome(() => astarGrid(c.grid, c.start, c.goal)), c.expected));
  }
});
