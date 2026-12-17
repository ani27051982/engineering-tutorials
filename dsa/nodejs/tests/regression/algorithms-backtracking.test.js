// Regression: fixtures/regression/algorithms/backtracking.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { nQueensSolutions, nQueensCount } from '../../algorithms/backtracking/nqueens/n-queens.js';
import { sudokuSolve } from '../../algorithms/backtracking/sudokusolver/sudoku-solver.js';
import { permutations } from '../../algorithms/backtracking/permutations/permutations.js';
import { subsets } from '../../algorithms/backtracking/subsets/subsets.js';
import { ratInMaze } from '../../algorithms/backtracking/ratinamaze/rat-in-a-maze.js';

const fixture = loadFixture('algorithms/backtracking.json');

/**
 * Runs `fn`, turning the lesson's documented error (RangeError) into the fixture value "error".
 * @param {() => unknown} fn
 * @returns {unknown}
 */
function outcome(fn) {
  try {
    return fn();
  } catch (error) {
    if (error instanceof RangeError) return 'error';
    throw error;
  }
}

describe('fixture algorithms/backtracking.json', () => {
  it('has every key', () => {
    for (const key of ['n_queens', 'sudoku', 'permutations', 'subsets', 'rat_in_maze']) assert.ok(fixture[key].length > 0, key);
  });
  for (const c of fixture.n_queens) {
    it(`n_queens(${c.n})`, () => {
      assert.deepEqual(outcome(() => nQueensCount(c.n)), c.count);
      if ('solutions' in c) assert.deepEqual(outcome(() => nQueensSolutions(c.n)), c.solutions);
    });
  }
  for (const c of fixture.sudoku) {
    it(`sudoku: ${c.name}`, () => {
      const before = JSON.stringify(c.grid);
      assert.deepEqual(outcome(() => sudokuSolve(c.grid)), c.expected);
      assert.equal(JSON.stringify(c.grid), before, 'input must not be mutated');
    });
  }
  for (const c of fixture.permutations) {
    it(`permutations: ${c.name}`, () => assert.deepEqual(permutations(c.items), c.expected));
  }
  for (const c of fixture.subsets) {
    it(`subsets: ${c.name}`, () => assert.deepEqual(subsets(c.items), c.expected));
  }
  for (const c of fixture.rat_in_maze) {
    it(`rat_in_maze: ${c.name}`, () => assert.deepEqual(outcome(() => ratInMaze(c.grid)), c.expected));
  }
});
