// Regression: fixtures/regression/algorithms/graphtraversal.json
// (traversal orders, cycle detection, connected components, bipartite check).
// Replaces the old algorithms-graph.test.js: its traversal cases were copied into this fixture.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreOutcome } from '../helpers/core-outcome.js';
import { normaliseGroups } from '../../algorithms/graphutil/groups.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { dfs } from '../../algorithms/graphtraversal/dfs/dfs.js';
import { hasCycle } from '../../algorithms/graphtraversal/cycledetection/has-cycle.js';
import { connectedComponents } from '../../algorithms/graphtraversal/connectedcomponents/connected-components.js';
import { bipartiteColoring, isBipartite } from '../../algorithms/graphtraversal/bipartitecheck/bipartite-check.js';

const fixture = loadFixture('algorithms/graphtraversal.json');

describe('fixture algorithms/graphtraversal.json traversal', () => {
  for (const c of fixture.traversal) {
    it(c.name, () => {
      assert.deepEqual(coreOutcome(() => bfs(c.n, c.edges, c.directed, c.source)), c.bfs);
      assert.deepEqual(coreOutcome(() => dfs(c.n, c.edges, c.directed, c.source)), c.dfs);
    });
  }
});

describe('fixture algorithms/graphtraversal.json cycle_detection', () => {
  for (const c of fixture.cycle_detection) {
    it(c.name, () => assert.equal(coreOutcome(() => hasCycle(c.n, c.edges, c.directed)), c.expected));
  }
});

describe('fixture algorithms/graphtraversal.json connected_components', () => {
  for (const c of fixture.connected_components) {
    it(c.name, () => {
      const result = coreOutcome(() => connectedComponents(c.n, c.edges));
      assert.deepEqual(result === 'error' ? result : normaliseGroups(result), c.expected);
    });
  }
});

describe('fixture algorithms/graphtraversal.json bipartite', () => {
  for (const c of fixture.bipartite) {
    it(c.name, () => {
      assert.equal(coreOutcome(() => isBipartite(c.n, c.edges)), c.expected);
      assert.deepEqual(coreOutcome(() => bipartiteColoring(c.n, c.edges)), c.coloring);
    });
  }
});
