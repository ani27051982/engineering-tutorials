// Unit tests for algorithms/graphordering/kosaraju.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { kosaraju } from '../../../../../algorithms/graphordering/kosaraju/kosaraju.js';

describe('kosaraju', () => {
  it('finds the classic three SCCs, normalised', () => {
    const edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]];
    assert.deepEqual(kosaraju(8, edges), [[0, 1, 2], [3, 4, 5], [6, 7]]);
  });
  it('gives singletons for a DAG and for isolated vertices', () => {
    assert.deepEqual(kosaraju(3, [[0, 1], [1, 2], [0, 2]]), [[0], [1], [2]]);
    assert.deepEqual(kosaraju(2, []), [[0], [1]]);
  });
  it('a self-loop does not merge anything', () => {
    assert.deepEqual(kosaraju(2, [[0, 0], [0, 1]]), [[0], [1]]);
  });
  it('does not merge two cycles joined one way (in either discovery order)', () => {
    assert.deepEqual(kosaraju(4, [[0, 1], [1, 0], [1, 2], [2, 3], [3, 2]]), [[0, 1], [2, 3]]);
    assert.deepEqual(kosaraju(4, [[3, 2], [2, 3], [2, 1], [1, 0], [0, 1]]), [[0, 1], [2, 3]]);
  });
  it('finds one big cycle and handles the empty graph', () => {
    assert.deepEqual(kosaraju(5, [[4, 0], [0, 1], [1, 2], [2, 3], [3, 4]]), [[0, 1, 2, 3, 4]]);
    assert.deepEqual(kosaraju(0, []), []);
  });
  it('rejects bad input', () => {
    assert.throws(() => kosaraju(2, [[2, 0]]), RangeError);
    assert.throws(() => kosaraju(-2, []), RangeError);
  });
});
