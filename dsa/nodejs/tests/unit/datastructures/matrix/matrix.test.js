// Unit tests for datastructures/matrix: Matrix in isolation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Matrix } from '../../../../datastructures/matrix/matrix.js';

const A = [[1, 2, 3], [4, 5, 6]]; // 2 x 3

describe('Matrix construction', () => {
  it('accepts [] as 0 x 0 and copies its rows', () => {
    const empty = Matrix.fromRows([]);
    assert.equal(empty.rowCount(), 0);
    assert.equal(empty.columnCount(), 0);
    assert.deepEqual(empty.toRows(), []);
    const rows = [[1, 2]];
    const m = new Matrix(rows);
    rows[0][0] = 99;
    assert.deepEqual(m.toRows(), [[1, 2]]);
    m.toRows()[0][1] = 77;
    assert.equal(m.get(0, 1), 2);
  });

  it('rejects [[]], ragged rows and non-lists', () => {
    for (const bad of [[[]], [[1, 2], [3]], [[1], []], [1, 2], 'x']) {
      assert.throws(() => Matrix.fromRows(bad), RangeError, JSON.stringify(bad));
    }
  });

  it('get checks bounds; zeros builds a zero matrix', () => {
    const m = Matrix.fromRows(A);
    assert.equal(m.get(1, 2), 6);
    assert.throws(() => m.get(2, 0), RangeError);
    assert.throws(() => m.get(0, -1), RangeError);
    assert.deepEqual(Matrix.zeros(2, 2).toRows(), [[0, 0], [0, 0]]);
    assert.deepEqual(Matrix.zeros(0, 3).toRows(), []);
  });
});

describe('Matrix arithmetic', () => {
  it('add is element-wise and needs equal shapes', () => {
    const m = Matrix.fromRows(A);
    assert.deepEqual(m.add(m).toRows(), [[2, 4, 6], [8, 10, 12]]);
    assert.deepEqual(Matrix.fromRows([]).add(Matrix.fromRows([])).toRows(), []);
    assert.throws(() => m.add(m.transpose()), RangeError);
  });

  it('multiply: (m x k)(k x n) -> m x n', () => {
    const m = Matrix.fromRows(A);
    const b = Matrix.fromRows([[1, 0], [0, 1], [2, -1]]);
    assert.deepEqual(m.multiply(b).toRows(), [[7, -1], [16, -1]]);
    assert.deepEqual(b.multiply(m).toRows(), [[1, 2, 3], [4, 5, 6], [-2, -1, 0]]);
    assert.deepEqual(Matrix.fromRows([[2]]).multiply(Matrix.fromRows([[3]])).toRows(), [[6]]);
    assert.deepEqual(Matrix.fromRows([]).multiply(Matrix.fromRows([])).toRows(), []);
    assert.throws(() => m.multiply(m), RangeError);
    assert.throws(() => Matrix.fromRows([]).multiply(m), RangeError);
  });

  it('multiplying by the identity changes nothing', () => {
    const identity = Matrix.fromRows([[1, 0, 0], [0, 1, 0], [0, 0, 1]]);
    assert.deepEqual(Matrix.fromRows(A).multiply(identity).toRows(), A);
  });
});

describe('Matrix reshaping and walks', () => {
  it('transpose swaps rows and columns', () => {
    assert.deepEqual(Matrix.fromRows(A).transpose().toRows(), [[1, 4], [2, 5], [3, 6]]);
    assert.deepEqual(Matrix.fromRows([[7]]).transpose().toRows(), [[7]]);
    assert.deepEqual(Matrix.fromRows([]).transpose().toRows(), []);
  });

  it('rotateClockwise: four rotations give the original back', () => {
    let m = Matrix.fromRows(A);
    assert.deepEqual(m.rotateClockwise().toRows(), [[4, 1], [5, 2], [6, 3]]);
    for (let k = 0; k < 4; k += 1) m = m.rotateClockwise();
    assert.deepEqual(m.toRows(), A);
    assert.deepEqual(Matrix.fromRows([[1, 2], [3, 4]]).rotateClockwise().toRows(), [[3, 1], [4, 2]]);
  });

  it('spiralOrder handles squares, single rows, single columns and 0 x 0', () => {
    assert.deepEqual(Matrix.fromRows([[1, 2, 3], [4, 5, 6], [7, 8, 9]]).spiralOrder(), [1, 2, 3, 6, 9, 8, 7, 4, 5]);
    assert.deepEqual(Matrix.fromRows([[1, 2, 3]]).spiralOrder(), [1, 2, 3]);
    assert.deepEqual(Matrix.fromRows([[1], [2], [3]]).spiralOrder(), [1, 2, 3]);
    assert.deepEqual(Matrix.fromRows([]).spiralOrder(), []);
  });

  it('searchSorted walks the staircase from the top-right', () => {
    const sorted = Matrix.fromRows([[1, 4, 7, 11], [2, 5, 8, 12], [3, 6, 9, 16], [10, 13, 14, 17]]);
    assert.deepEqual(sorted.searchSorted(5), [1, 1]);
    assert.deepEqual(sorted.searchSorted(10), [3, 0]);
    assert.deepEqual(sorted.searchSorted(17), [3, 3]);
    assert.deepEqual(sorted.searchSorted(15), [-1, -1]);
    assert.deepEqual(sorted.searchSorted(0), [-1, -1]);
    assert.deepEqual(Matrix.fromRows([]).searchSorted(1), [-1, -1]);
    // duplicates: the first position the walk meets
    assert.deepEqual(Matrix.fromRows([[1, 2, 2], [2, 2, 3]]).searchSorted(2), [0, 2]);
  });
});
