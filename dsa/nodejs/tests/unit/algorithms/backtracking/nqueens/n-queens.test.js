// Unit tests for algorithms/backtracking/nqueens.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { nQueensSolutions, nQueensCount } from '../../../../../algorithms/backtracking/nqueens/n-queens.js';

/** No two queens share a column or a diagonal. */
function isValid(columns) {
  return columns.every((c, r) => columns.every((c2, r2) => r === r2 || (c !== c2 && Math.abs(c - c2) !== Math.abs(r - r2))));
}

describe('nQueens', () => {
  it('has one empty solution for n = 0 and one for n = 1', () => {
    assert.deepEqual(nQueensSolutions(0), [[]]);
    assert.deepEqual(nQueensSolutions(1), [[0]]);
  });
  it('has no solution for n = 2 and n = 3', () => {
    assert.deepEqual(nQueensSolutions(2), []);
    assert.equal(nQueensCount(3), 0);
  });
  it('lists the n = 4 solutions in lexicographic order', () => {
    assert.deepEqual(nQueensSolutions(4), [[1, 3, 0, 2], [2, 0, 3, 1]]);
  });
  it('counts the known sequence', () => {
    assert.deepEqual([0, 1, 2, 3, 4, 5, 6, 7, 8].map(nQueensCount), [1, 1, 0, 0, 2, 10, 4, 40, 92]);
  });
  it('returns only valid, sorted, distinct solutions for n = 6', () => {
    const solutions = nQueensSolutions(6);
    assert.equal(solutions.length, 4);
    assert.ok(solutions.every(isValid));
    const keys = solutions.map((s) => s.join(','));
    assert.deepEqual(keys, [...keys].sort());
  });
  it('throws RangeError on a negative or non-integer size', () => {
    assert.throws(() => nQueensSolutions(-1), RangeError);
    assert.throws(() => nQueensCount(-1), RangeError);
    assert.throws(() => nQueensCount(2.5), RangeError);
  });
});
