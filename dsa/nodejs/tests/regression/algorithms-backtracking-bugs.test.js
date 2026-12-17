// Named regression tests for the backtracking lessons. The test name says which bug; the comment
// says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { nQueensSolutions, nQueensCount } from '../../algorithms/backtracking/nqueens/n-queens.js';
import { sudokuSolve } from '../../algorithms/backtracking/sudokusolver/sudoku-solver.js';
import { permutations } from '../../algorithms/backtracking/permutations/permutations.js';
import { subsets } from '../../algorithms/backtracking/subsets/subsets.js';
import { ratInMaze } from '../../algorithms/backtracking/ratinamaze/rat-in-a-maze.js';

it('nQueens checks both diagonal directions', () => {
  // Broken version: only the `\` diagonal checked; n = 4 then had many more "solutions".
  assert.equal(nQueensCount(4), 2);
  assert.equal(nQueensCount(8), 92);
});

it('nQueens returns no partial board for n = 2 and n = 3', () => {
  assert.deepEqual(nQueensSolutions(2), []);
  assert.deepEqual(nQueensSolutions(3), []);
});

it('sudokuSolve rejects clashing givens before searching', () => {
  // Broken version: two 3s in the first row were accepted and the solver "solved" around them.
  const grid = Array.from({ length: 9 }, () => new Array(9).fill(0));
  grid[0][0] = 3;
  grid[0][5] = 3;
  assert.throws(() => sudokuSolve(grid), RangeError);
});

it('sudokuSolve uses the 3x3 box origin floor(r / 3) * 3', () => {
  // Broken version: 3 * (r / 3) === r, so the "box" check looked at the wrong cells and the
  // solution repeated a digit inside a box. An empty grid exposes it on the first rows.
  const solved = sudokuSolve(Array.from({ length: 9 }, () => new Array(9).fill(0)));
  for (let br = 0; br < 9; br += 3) {
    for (let bc = 0; bc < 9; bc += 3) {
      const box = new Set();
      for (let i = 0; i < 3; i += 1) for (let j = 0; j < 3; j += 1) box.add(solved[br + i][bc + j]);
      assert.equal(box.size, 9);
    }
  }
});

it('permutations follow used-position order, not swap order', () => {
  // Broken version: swap-based generation gave [1,2,3],[1,3,2],[2,1,3],[2,3,1],[3,2,1],[3,1,2].
  assert.deepEqual(permutations([1, 2, 3]).slice(-2), [[3, 1, 2], [3, 2, 1]]);
  assert.deepEqual(permutations([3, 1, 2]).slice(0, 3), [[3, 1, 2], [3, 2, 1], [1, 3, 2]]);
});

it('subsets record a copy at every node (pre-order), not only at leaves', () => {
  // Broken versions: include/exclude leaves gave [1,2,3] first; pushing the live array gave [[],[],...].
  assert.deepEqual(subsets([1, 2]), [[], [1], [1, 2], [2]]);
});

it('ratInMaze tries U and L moves too', () => {
  // Broken version: only D and R found nothing in a maze that must go back up.
  assert.deepEqual(ratInMaze([[1, 1, 1], [0, 0, 1], [1, 1, 1], [1, 0, 0], [1, 1, 1]]), ['RRDDLLDDRR']);
});

it('ratInMaze unmarks cells on the way back (open 3x3 has 12 paths)', () => {
  // Broken version: cells stayed marked after a dead end, losing paths.
  assert.equal(ratInMaze([[1, 1, 1], [1, 1, 1], [1, 1, 1]]).length, 12);
});
