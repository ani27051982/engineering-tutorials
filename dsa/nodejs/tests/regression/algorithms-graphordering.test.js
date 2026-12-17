// Regression: fixtures/regression/algorithms/graphordering.json
// (Kahn and DFS topological sorts, Kosaraju and Tarjan SCCs).
// Replaces the topological part of the old algorithms-graph.test.js.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreOutcome } from '../helpers/core-outcome.js';
import { normaliseGroups } from '../../algorithms/graphutil/groups.js';
import { topologicalSortKahn } from '../../algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js';
import { topologicalSortDfs } from '../../algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js';
import { kosaraju } from '../../algorithms/graphordering/kosaraju/kosaraju.js';
import { tarjan } from '../../algorithms/graphordering/tarjan/tarjan.js';

const fixture = loadFixture('algorithms/graphordering.json');

describe('fixture algorithms/graphordering.json topological', () => {
  for (const c of fixture.topological) {
    it(c.name, () => {
      assert.deepEqual(coreOutcome(() => topologicalSortKahn(c.n, c.edges)), c.kahn);
      assert.deepEqual(coreOutcome(() => topologicalSortDfs(c.n, c.edges)), c.dfs);
    });
  }
});

describe('fixture algorithms/graphordering.json strongly_connected_components', () => {
  for (const c of fixture.strongly_connected_components) {
    it(c.name, () => {
      for (const scc of [kosaraju, tarjan]) {
        const result = coreOutcome(() => scc(c.n, c.edges));
        assert.deepEqual(result === 'error' ? result : normaliseGroups(result), c.expected, scc.name);
      }
    });
  }
});
