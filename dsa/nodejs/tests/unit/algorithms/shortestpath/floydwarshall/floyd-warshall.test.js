// Unit tests for algorithms/shortestpath/floydwarshall.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { floydWarshall } from '../../../../../algorithms/shortestpath/floydwarshall/floyd-warshall.js';
import { NegativeCycleError } from '../../../../../algorithms/shortestpath/bellmanford/bellman-ford.js';

describe('floydWarshall', () => {
  it('computes all pairs on a directed graph with nulls for unreachable pairs', () => {
    assert.deepEqual(floydWarshall(4, [[0, 1, 5], [0, 3, 10], [1, 2, 3], [2, 3, 1]], true), [
      [0, 5, 8, 9], [null, 0, 3, 4], [null, null, 0, 1], [null, null, null, 0],
    ]);
  });
  it('is symmetric on an undirected graph', () => {
    const d = floydWarshall(3, [[0, 1, 2], [1, 2, 3]], false);
    assert.deepEqual(d, [[0, 2, 5], [2, 0, 3], [5, 3, 0]]);
  });
  it('keeps the cheapest parallel edge and ignores positive self-loops', () => {
    assert.deepEqual(floydWarshall(2, [[0, 1, 9], [0, 1, 4], [0, 0, 3]], true), [[0, 4], [null, 0]]);
  });
  it('handles negative edges without cycles', () => {
    assert.deepEqual(floydWarshall(3, [[0, 1, 2], [1, 2, -5]], true)[0], [0, 2, -3]);
  });
  it('throws on any negative cycle, even one unreachable from vertex 0', () => {
    assert.throws(() => floydWarshall(3, [[1, 2, 1], [2, 1, -2]], true), NegativeCycleError);
    assert.throws(() => floydWarshall(1, [[0, 0, -1]], true), RangeError);
    assert.throws(() => floydWarshall(2, [[0, 1, -1]], false), RangeError);
  });
  it('returns [] for the empty graph and [[0]] for one vertex', () => {
    assert.deepEqual(floydWarshall(0, [], true), []);
    assert.deepEqual(floydWarshall(1, [], false), [[0]]);
  });
  it('rejects bad endpoints', () => assert.throws(() => floydWarshall(2, [[0, 2]], true), RangeError));
});
