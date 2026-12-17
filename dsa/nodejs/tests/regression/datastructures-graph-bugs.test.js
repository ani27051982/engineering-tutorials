// Named regression tests for the graph data structure (contract section 9).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AdjacencyListGraph } from '../../datastructures/graph/adjacency-list-graph.js';
import { AdjacencyMatrixGraph } from '../../datastructures/graph/adjacency-matrix-graph.js';

for (const Graph of [AdjacencyListGraph, AdjacencyMatrixGraph]) {
  describe(`DS graph (${Graph.name}): known bugs`, () => {
    it('undirected_remove_edge_removes_both_directions', () => {
      // Broken version: removes v from u's list only, leaving a half edge v -> u.
      const graph = new Graph(3, false);
      graph.addEdge(0, 1);
      assert.equal(graph.removeEdge(1, 0), true);
      assert.equal(graph.hasEdge(0, 1), false);
      assert.equal(graph.hasEdge(1, 0), false);
      assert.deepEqual(graph.neighbors(0), []);
      assert.equal(graph.edgeCount(), 0);
    });

    it('graph_rejects_parallel_edges_and_self_loops', () => {
      // Broken version (list): appends duplicates; the matrix cannot represent them, so both refuse.
      const graph = new Graph(3, true);
      assert.equal(graph.addEdge(0, 1), true);
      assert.equal(graph.addEdge(0, 1), false);
      assert.throws(() => graph.addEdge(2, 2), RangeError);
      assert.equal(graph.degree(0), 1);
      assert.equal(graph.edgeCount(), 1);
    });

    it('undirected_edges_listed_once', () => {
      // Broken version: edges() emits both [0, 3] and [3, 0].
      const graph = new Graph(4, false);
      graph.addEdge(3, 0);
      graph.addEdge(1, 2);
      assert.equal(graph.addEdge(0, 3), false);
      assert.deepEqual(graph.edges(), [[0, 3], [1, 2]]);
      assert.equal(graph.edgeCount(), 2);
    });
  });
}
