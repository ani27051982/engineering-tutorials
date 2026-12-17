// Regression: fixtures/regression/algorithms/minimumspanningtree.json (Kruskal and Prim).
// Kruskal must match `kruskal_edges` exactly (order and orientation). Prim must match the
// total weight and edge count, and the normalised edge set only when the MST is unique.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { coreIsForest, coreOutcome } from '../helpers/core-outcome.js';
import { normaliseEdges } from '../../algorithms/graphutil/groups.js';
import { kruskal } from '../../algorithms/minimumspanningtree/kruskal/kruskal.js';
import { prim } from '../../algorithms/minimumspanningtree/prim/prim.js';

const fixture = loadFixture('algorithms/minimumspanningtree.json');

/** @param {number[][]} edges @returns {number} */
const totalWeight = (edges) => edges.reduce((sum, [, , w]) => sum + w, 0);

describe('fixture algorithms/minimumspanningtree.json mst via kruskal', () => {
  for (const c of fixture.mst) {
    it(c.name, () => {
      const result = coreOutcome(() => kruskal(c.n, c.edges));
      if (c.kruskal_edges === 'error') {
        assert.equal(result, 'error');
        return;
      }
      assert.deepEqual(result, c.kruskal_edges);
      assert.equal(totalWeight(result), c.total_weight);
      assert.equal(result.length, c.edge_count);
    });
  }
});

describe('fixture algorithms/minimumspanningtree.json mst via prim', () => {
  for (const c of fixture.mst) {
    it(c.name, () => {
      const result = coreOutcome(() => prim(c.n, c.edges));
      if (c.total_weight === 'error') {
        assert.equal(result, 'error');
        return;
      }
      assert.equal(totalWeight(result), c.total_weight);
      assert.equal(result.length, c.edge_count);
      assert.ok(coreIsForest(c.n, result), 'prim result must be acyclic');
      if (c.mst_unique) assert.deepEqual(normaliseEdges(result), c.normalised_edges);
    });
  }
});
