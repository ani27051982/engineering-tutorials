// Integration: Kruskal and Prim give spanning forests of the same total weight and size
// (n - components, using the connected-components lesson), both acyclic (cycle-detection
// lesson), both connecting exactly the original components; equal edge sets when weights differ.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { kruskal } from '../../algorithms/minimumspanningtree/kruskal/kruskal.js';
import { prim } from '../../algorithms/minimumspanningtree/prim/prim.js';
import { connectedComponents } from '../../algorithms/graphtraversal/connectedcomponents/connected-components.js';
import { hasCycle } from '../../algorithms/graphtraversal/cycledetection/has-cycle.js';
import { normaliseEdges } from '../../algorithms/graphutil/groups.js';
import { mulberry32, randomInt } from '../helpers/random.js';
import { coreRandomEdges } from '../helpers/core-random-graph.js';

/** @param {number[][]} edges @returns {number} */
const total = (edges) => edges.reduce((sum, [, , w]) => sum + w, 0);

describe('Kruskal and Prim agree', () => {
  const random = mulberry32(77);

  it('same total weight and edge count on random multigraphs (ties, negatives, self-loops)', () => {
    for (let round = 0; round < 80; round += 1) {
      const n = randomInt(random, 1, 12);
      const edges = coreRandomEdges(random, n, randomInt(random, 0, 25), -5, 5);
      const viaKruskal = kruskal(n, edges);
      const viaPrim = prim(n, edges);
      const components = connectedComponents(n, edges);
      assert.equal(total(viaPrim), total(viaKruskal));
      assert.equal(viaKruskal.length, n - components.length);
      assert.equal(viaPrim.length, n - components.length);
      assert.equal(hasCycle(n, viaKruskal, false), false);
      assert.equal(hasCycle(n, viaPrim, false), false);
      assert.deepEqual(connectedComponents(n, viaKruskal), components);
      assert.deepEqual(connectedComponents(n, viaPrim), components);
    }
  });

  it('identical edge sets when all weights are distinct (the MST is then unique)', () => {
    for (let round = 0; round < 40; round += 1) {
      const n = randomInt(random, 2, 10);
      const edges = coreRandomEdges(random, n, randomInt(random, 1, 20), 0, 0).map(([u, v], i) => [u, v, i * 7 - 50]);
      assert.deepEqual(normaliseEdges(prim(n, edges)), normaliseEdges(kruskal(n, edges)));
    }
  });
});
