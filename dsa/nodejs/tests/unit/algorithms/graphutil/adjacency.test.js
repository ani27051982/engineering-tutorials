// Unit tests for algorithms/graphutil/adjacency (ported from the old Graph construction tests).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  buildAdjacencyList, inDegrees, checkVertex, checkVertexCount, UNREACHABLE,
} from '../../../../algorithms/graphutil/adjacency.js';

describe('buildAdjacencyList', () => {
  it('stores undirected edges in both lists, in insertion order', () => {
    const adjacency = buildAdjacencyList(3, [[0, 2], [0, 1, 5]], false);
    assert.deepEqual(adjacency[0], [{ to: 2, weight: 1 }, { to: 1, weight: 5 }]);
    assert.deepEqual(adjacency[1], [{ to: 0, weight: 5 }]);
    assert.deepEqual(adjacency[2], [{ to: 0, weight: 1 }]);
  });
  it('stores directed edges once', () => {
    const adjacency = buildAdjacencyList(2, [[0, 1]], true);
    assert.deepEqual(adjacency, [[{ to: 1, weight: 1 }], []]);
  });
  it('defaults to undirected and handles an empty graph', () => {
    assert.deepEqual(buildAdjacencyList(2, [[0, 1]]), [[{ to: 1, weight: 1 }], [{ to: 0, weight: 1 }]]);
    assert.deepEqual(buildAdjacencyList(0, []), []);
  });
  it('rejects out-of-range vertices and bad vertex counts', () => {
    assert.throws(() => buildAdjacencyList(2, [[0, 2]]), RangeError);
    assert.throws(() => buildAdjacencyList(2, [[-1, 0]]), RangeError);
    assert.throws(() => buildAdjacencyList(-1, []), RangeError);
    assert.throws(() => buildAdjacencyList(1.5, []), RangeError);
  });
});

describe('inDegrees and checks', () => {
  it('counts incoming directed edges', () => {
    assert.deepEqual(inDegrees(3, [[0, 1], [2, 1], [1, 2]]), [0, 2, 1]);
  });
  it('checkVertex and checkVertexCount throw RangeError', () => {
    assert.throws(() => checkVertex(3, 3), RangeError);
    assert.throws(() => checkVertex(3, 0.5), RangeError);
    assert.doesNotThrow(() => checkVertex(3, 2));
    assert.throws(() => checkVertexCount(-2), RangeError);
  });
  it('UNREACHABLE is -1, as the fixtures encode it', () => {
    assert.equal(UNREACHABLE, -1);
  });
});
