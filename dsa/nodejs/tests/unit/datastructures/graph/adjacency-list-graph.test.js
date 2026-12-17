// Unit tests for datastructures/graph: AdjacencyListGraph in isolation.
// The two representations share their interface, so these tests mirror each other.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { AdjacencyListGraph } from '../../../../datastructures/graph/adjacency-list-graph.js';

describe('AdjacencyListGraph', () => {
  it('starts with n isolated vertices and rejects a bad n', () => {
    const graph = new AdjacencyListGraph(4);
    assert.equal(graph.vertexCount(), 4);
    assert.equal(graph.edgeCount(), 0);
    assert.equal(graph.isDirected(), false);
    assert.deepEqual(graph.edges(), []);
    assert.deepEqual(graph.neighbors(2), []);
    assert.equal(new AdjacencyListGraph(0).vertexCount(), 0);
    assert.throws(() => new AdjacencyListGraph(-1), RangeError);
  });

  it('undirected: an edge is stored both ways and counted once', () => {
    const graph = new AdjacencyListGraph(4, false);
    assert.equal(graph.addEdge(2, 0), true);
    assert.equal(graph.addEdge(0, 2), false);
    graph.addEdge(0, 3);
    graph.addEdge(0, 1);
    assert.deepEqual(graph.neighbors(0), [1, 2, 3]); // ascending, not insertion order
    assert.equal(graph.hasEdge(2, 0), true);
    assert.equal(graph.degree(0), 3);
    assert.equal(graph.inDegree(0), 3);
    assert.equal(graph.degree(2), 1);
    assert.deepEqual(graph.edges(), [[0, 1], [0, 2], [0, 3]]);
    assert.equal(graph.edgeCount(), 3);
  });

  it('directed: out-degree, in-degree and one-way edges', () => {
    const graph = new AdjacencyListGraph(3, true);
    graph.addEdge(0, 1);
    graph.addEdge(2, 1);
    graph.addEdge(1, 0);
    assert.equal(graph.hasEdge(0, 1), true);
    assert.equal(graph.hasEdge(1, 2), false);
    assert.equal(graph.degree(1), 1);
    assert.equal(graph.inDegree(1), 2);
    assert.deepEqual(graph.edges(), [[0, 1], [1, 0], [2, 1]]);
    assert.equal(graph.removeEdge(1, 0), true);
    assert.equal(graph.hasEdge(0, 1), true, 'removing 1->0 keeps 0->1');
    assert.equal(graph.removeEdge(1, 0), false);
    assert.equal(graph.edgeCount(), 2);
  });

  it('rejects out-of-range vertices and self-loops without changing anything', () => {
    const graph = new AdjacencyListGraph(2);
    assert.throws(() => graph.addEdge(0, 2), RangeError);
    assert.throws(() => graph.addEdge(1, 1), RangeError);
    assert.throws(() => graph.removeEdge(-1, 0), RangeError);
    assert.throws(() => graph.hasEdge(0, 5), RangeError);
    assert.throws(() => graph.neighbors(2), RangeError);
    assert.throws(() => graph.degree(-1), RangeError);
    assert.throws(() => graph.inDegree(9), RangeError);
    assert.equal(graph.edgeCount(), 0);
  });

  it('neighbors returns a copy', () => {
    const graph = new AdjacencyListGraph(3);
    graph.addEdge(0, 1);
    graph.neighbors(0).push(2);
    assert.deepEqual(graph.neighbors(0), [1]);
  });
});
