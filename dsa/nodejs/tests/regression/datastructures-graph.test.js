// Regression: replays fixtures/regression/datastructures/graph.json (args = [n, directed])
// against BOTH representations: they must give identical answers to every query.
//
// Author: Animesh Kumar Dubey
import { describe } from 'node:test';
import { describeKeyedOpScripts } from './support/datastructures-ds-fixtures.js';
import { AdjacencyListGraph } from '../../datastructures/graph/adjacency-list-graph.js';
import { AdjacencyMatrixGraph } from '../../datastructures/graph/adjacency-matrix-graph.js';

for (const Graph of [AdjacencyListGraph, AdjacencyMatrixGraph]) {
  describe(Graph.name, () => {
    describeKeyedOpScripts('datastructures/graph.json', 'cases', (n, directed) => new Graph(n, directed));
  });
}
