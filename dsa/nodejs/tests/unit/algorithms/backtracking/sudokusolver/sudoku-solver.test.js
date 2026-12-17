// Unit tests for algorithms/backtracking/sudokusolver.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { sudokuSolve } from '../../../../../algorithms/backtracking/sudokusolver/sudoku-solver.js';

const PUZZLE = [
  [5, 3, 0, 0, 7, 0, 0, 0, 0],
  [6, 0, 0, 1, 9, 5, 0, 0, 0],
  [0, 9, 8, 0, 0, 0, 0, 6, 0],
  [8, 0, 0, 0, 6, 0, 0, 0, 3],
  [4, 0, 0, 8, 0, 3, 0, 0, 1],
  [7, 0, 0, 0, 2, 0, 0, 0, 6],
  [0, 6, 0, 0, 0, 0, 2, 8, 0],
  [0, 0, 0, 4, 1, 9, 0, 0, 5],
  [0, 0, 0, 0, 8, 0, 0, 7, 9],
];
const empty = () => Array.from({ length: 9 }, () => new Array(9).fill(0));

/** Every row, column and box holds 1..9 exactly once. */
function isSolved(g) {
  const ok = (cells) => [...cells].sort().join('') === '123456789';
  for (let i = 0; i < 9; i += 1) {
    if (!ok(g[i]) || !ok(g.map((row) => row[i]))) return false;
    const br = 3 * Math.floor(i / 3);
    const bc = 3 * (i % 3);
    if (!ok([0, 1, 2].flatMap((r) => [0, 1, 2].map((c) => g[br + r][bc + c])))) return false;
  }
  return true;
}

describe('sudokuSolve', () => {
  it('solves a classic puzzle, keeping the givens, without mutating the input', () => {
    const before = JSON.stringify(PUZZLE);
    const solved = sudokuSolve(PUZZLE);
    assert.ok(isSolved(solved));
    PUZZLE.forEach((row, r) => row.forEach((v, c) => { if (v) assert.equal(solved[r][c], v); }));
    assert.equal(JSON.stringify(PUZZLE), before);
    assert.deepEqual(solved[0], [5, 3, 4, 6, 7, 8, 9, 1, 2]);
  });
  it('returns a full grid unchanged (as a copy)', () => {
    const solved = sudokuSolve(PUZZLE);
    const again = sudokuSolve(solved);
    assert.deepEqual(again, solved);
    assert.notEqual(again, solved);
  });
  it('fills an empty grid with the first solution in search order', () => {
    assert.deepEqual(sudokuSolve(empty())[0], [1, 2, 3, 4, 5, 6, 7, 8, 9]);
  });
  it('throws RangeError on a wrong shape', () => {
    assert.throws(() => sudokuSolve([]), RangeError);
    assert.throws(() => sudokuSolve(empty().slice(1)), RangeError);
    assert.throws(() => sudokuSolve(empty().map((row) => row.slice(1))), RangeError);
  });
  it('throws RangeError on a value outside 0..9', () => {
    const grid = empty();
    grid[4][4] = 10;
    assert.throws(() => sudokuSolve(grid), RangeError);
    grid[4][4] = -1;
    assert.throws(() => sudokuSolve(grid), RangeError);
  });
  it('throws RangeError on clashing givens (row, column, box)', () => {
    for (const [[r1, c1], [r2, c2]] of [[[0, 0], [0, 8]], [[0, 0], [8, 0]], [[0, 0], [2, 2]]]) {
      const grid = empty();
      grid[r1][c1] = 5;
      grid[r2][c2] = 5;
      assert.throws(() => sudokuSolve(grid), RangeError);
    }
  });
  it('throws RangeError when there is no solution', () => {
    const grid = empty();
    grid[0] = [0, 1, 2, 3, 4, 5, 6, 7, 8];
    grid[4][0] = 9; // the top-left cell has no candidate left
    assert.throws(() => sudokuSolve(grid), RangeError);
  });
});
