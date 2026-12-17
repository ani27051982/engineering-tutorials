// Named regression tests for the matrix lesson (contract section 13).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Matrix } from '../../datastructures/matrix/matrix.js';

describe('DS matrix: known bugs', () => {
  it('spiral_single_row_or_column_not_repeated (3x4 and 4x3 cases)', () => {
    // Broken version: walks the "bottom row"/"left column" legs even when only one row or
    // column remains, emitting the middle entries twice.
    const wide = Matrix.fromRows([[1, 2, 3, 4], [5, 6, 7, 8], [9, 10, 11, 12]]);
    assert.deepEqual(wide.spiralOrder(), [1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7]);
    const tall = Matrix.fromRows([[1, 2, 3], [4, 5, 6], [7, 8, 9], [10, 11, 12]]);
    assert.deepEqual(tall.spiralOrder(), [1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8]);
  });

  it('rotate_clockwise_rectangular_swaps_dimensions', () => {
    // Broken version: the in-place square rotation, which keeps an m x n shape.
    const rotated = Matrix.fromRows([[1, 2, 3], [4, 5, 6]]).rotateClockwise();
    assert.deepEqual(rotated.toRows(), [[4, 1], [5, 2], [6, 3]]);
    assert.equal(rotated.rowCount(), 3);
    assert.equal(rotated.columnCount(), 2);
  });

  it('multiply_checks_inner_dimensions', () => {
    // Broken version: checks rows(a) == rows(b), accepting 2x3 * 2x3 and reading undefined.
    const a = Matrix.fromRows([[1, 2, 3], [4, 5, 6]]);
    assert.throws(() => a.multiply(a), RangeError);
    assert.deepEqual(a.multiply(a.transpose()).toRows(), [[14, 32], [32, 77]]);
  });
});
