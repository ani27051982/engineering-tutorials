// Unit tests for algorithms/shortestpath/bellmanford.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bellmanFord, NegativeCycleError } from '../../../../../algorithms/shortestpath/bellmanford/bellman-ford.js';

describe('bellmanFord', () => {
  it('handles negative edges without a cycle', () => {
    assert.deepEqual(bellmanFord(4, [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]], true, 0), [0, 4, 1, 3]);
  });
  it('returns negative distances as real values and null for unreachable vertices', () => {
    assert.deepEqual(bellmanFord(3, [[0, 1, -1]], true, 0), [0, -1, null]);
  });
  it('uses weight 1 by default and both directions when undirected', () => {
    assert.deepEqual(bellmanFord(3, [[0, 1], [1, 2]], false, 2), [2, 1, 0]);
  });
  it('accepts a zero-weight cycle', () => {
    assert.deepEqual(bellmanFord(3, [[0, 1, 1], [1, 2, -1], [2, 1, 1]], true, 0), [0, 1, 0]);
  });
  it('throws NegativeCycleError (a RangeError) for a reachable negative cycle', () => {
    assert.throws(() => bellmanFord(3, [[0, 1, 1], [1, 2, -2], [2, 1, 1]], true, 0), NegativeCycleError);
    assert.throws(() => bellmanFord(1, [[0, 0, -1]], true, 0), RangeError);
    assert.throws(() => bellmanFord(2, [[0, 1, -1]], false, 0), NegativeCycleError);
  });
  it('ignores a negative cycle the source cannot reach', () => {
    assert.deepEqual(bellmanFord(3, [[1, 2, -1], [2, 1, -1]], true, 0), [0, null, null]);
  });
  it('rejects bad input', () => {
    assert.throws(() => bellmanFord(2, [], true, 2), RangeError);
    assert.throws(() => bellmanFord(2, [[0, 3, 1]], true, 0), RangeError);
    assert.throws(() => bellmanFord(0, [], true, 0), RangeError);
  });
  it('NegativeCycleError has a helpful name', () => {
    assert.equal(new NegativeCycleError().name, 'NegativeCycleError');
  });
});
