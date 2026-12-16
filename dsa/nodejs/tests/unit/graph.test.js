// Unit tests for algorithms/graph: Graph and its MinHeap.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Graph, UNREACHABLE } from '../../algorithms/graph/graph.js';
import { MinHeap } from '../../algorithms/graph/min-heap.js';

describe('Graph construction', () => {
  it('stores undirected edges in both lists, in insertion order', () => {
    const g = new Graph(3);
    g.addEdge(0, 2);
    g.addEdge(0, 1, 5);
    assert.deepEqual(g.neighbors(0), [{ to: 2, weight: 1 }, { to: 1, weight: 5 }]);
    assert.deepEqual(g.neighbors(1), [{ to: 0, weight: 5 }]);
  });
  it('stores directed edges once', () => {
    const g = new Graph(2, true);
    g.addEdge(0, 1);
    assert.deepEqual(g.neighbors(1), []);
    assert.equal(g.isDirected(), true);
  });
  it('rejects out-of-range vertices', () => {
    const g = new Graph(2);
    assert.throws(() => g.addEdge(0, 2), RangeError);
    assert.throws(() => g.bfs(-1), RangeError);
    assert.throws(() => new Graph(-1), RangeError);
  });
});

describe('traversals', () => {
  const tree = Graph.fromEdges(6, [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]);
  it('bfs visits level by level', () => {
    assert.deepEqual(tree.bfs(0), [0, 1, 2, 3, 4, 5]);
  });
  it('dfs goes deep first, in adjacency order', () => {
    assert.deepEqual(tree.dfs(0), [0, 1, 3, 4, 2, 5]);
  });
  it('only reaches the source component', () => {
    const g = Graph.fromEdges(3, [[0, 1]]);
    assert.deepEqual(g.bfs(2), [2]);
    assert.deepEqual(g.dfs(0), [0, 1]);
  });
});

describe('dijkstra', () => {
  it('finds shortest weighted distances and -1 for unreachable', () => {
    const g = Graph.fromEdges(5, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1]], true);
    assert.deepEqual(g.dijkstra(0), [0, 3, 1, 4, UNREACHABLE]);
  });
  it('refuses negative weights', () => {
    const g = Graph.fromEdges(2, [[0, 1, -1]], true);
    assert.throws(() => g.dijkstra(0), RangeError);
  });
});

describe('topologicalSort', () => {
  it('orders a DAG with Kahn and a FIFO queue', () => {
    const g = Graph.fromEdges(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]], true);
    assert.deepEqual(g.topologicalSort(), [4, 5, 2, 0, 3, 1]);
  });
  it('returns [] on a cycle', () => {
    assert.deepEqual(Graph.fromEdges(2, [[0, 1], [1, 0]], true).topologicalSort(), []);
  });
  it('rejects undirected graphs', () => {
    assert.throws(() => new Graph(2).topologicalSort(), TypeError);
  });
});

describe('MinHeap', () => {
  it('pops in ascending priority order', () => {
    const heap = new MinHeap();
    [5, 1, 4, 1, 3, 9, 2].forEach((p) => heap.push(p, `v${p}`));
    const popped = [];
    while (heap.size() > 0) popped.push(heap.pop()[0]);
    assert.deepEqual(popped, [1, 1, 2, 3, 4, 5, 9]);
    assert.equal(heap.pop(), undefined);
  });
});
