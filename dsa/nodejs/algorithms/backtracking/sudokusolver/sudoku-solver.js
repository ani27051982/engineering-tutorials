/**
 * Sudoku solver by plain backtracking over the empty cells.
 *
 * @module algorithms/backtracking/sudokusolver/sudoku-solver
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Can digit `v` go at `(r, c)` without repeating in its row, column or 3x3 box?
 * The box origin is `3 * Math.floor(r / 3)`: plain `/` would give a fractional index.
 * @param {number[][]} g
 * @param {number} r
 * @param {number} c
 * @param {number} v
 * @returns {boolean}
 */
function canPlace(g, r, c, v) {
  for (let k = 0; k < 9; k += 1) {
    if (g[r][k] === v || g[k][c] === v) return false;
  }
  const br = 3 * Math.floor(r / 3);
  const bc = 3 * Math.floor(c / 3);
  for (let i = 0; i < 3; i += 1) {
    for (let j = 0; j < 3; j += 1) {
      if (g[br + i][bc + j] === v) return false;
    }
  }
  return true;
}

/**
 * Solves a 9x9 sudoku (`0` = empty) and returns the solved grid as a NEW array; the input
 * is not changed.
 *
 * Validation, in this order: exactly 9 rows of 9 cells; every value an integer in 0..9; the
 * givens do not already clash in a row, column or box; and finally the search must succeed.
 *
 * Search: the empty cells in row-major order; for each, digits 1..9 ascending; place a digit
 * that fits, recurse to the next empty cell, and on a dead end reset the cell to 0 and try the
 * next digit. On a puzzle with several solutions this returns the first in that order.
 *
 * Time O(9^m) worst case for m empty cells (pruning makes real puzzles fast); space O(m) for the
 * recursion plus the 81-cell copy.
 * @param {ReadonlyArray<readonly number[]>} grid 9 rows of 9 integers 0..9
 * @returns {number[][]} the solved grid
 * @throws {RangeError} on a wrong shape, a value outside 0..9, clashing givens or no solution
 */
export function sudokuSolve(grid) {
  if (grid.length !== 9 || grid.some((row) => row.length !== 9)) {
    throw new RangeError('grid must have exactly 9 rows of 9 cells');
  }
  for (const row of grid) {
    for (const v of row) {
      if (!Number.isInteger(v) || v < 0 || v > 9) throw new RangeError(`cells must be integers 0..9, got ${v}`);
    }
  }
  const g = grid.map((row) => [...row]);
  for (let r = 0; r < 9; r += 1) {
    for (let c = 0; c < 9; c += 1) {
      const v = g[r][c];
      if (v === 0) continue;
      g[r][c] = 0; // lift the given out so it does not "clash" with itself
      if (!canPlace(g, r, c, v)) throw new RangeError(`given ${v} at (${r}, ${c}) clashes with another given`);
      g[r][c] = v;
    }
  }
  /** @type {Array<[number, number]>} */
  const empties = [];
  for (let r = 0; r < 9; r += 1) {
    for (let c = 0; c < 9; c += 1) if (g[r][c] === 0) empties.push([r, c]);
  }
  /**
   * @param {number} k index into `empties`
   * @returns {boolean} true once every empty cell from k on is filled
   */
  const fill = (k) => {
    if (k === empties.length) return true;
    const [r, c] = empties[k];
    for (let v = 1; v <= 9; v += 1) {
      if (canPlace(g, r, c, v)) {
        g[r][c] = v;
        if (fill(k + 1)) return true;
      }
    }
    g[r][c] = 0; // restore before backtracking, or canPlace sees a stale digit
    return false;
  };
  if (!fill(0)) throw new RangeError('the puzzle has no solution');
  return g;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link sudokuSolve}: a classic puzzle printed before and after, the untouched
 * input, and the errors for a bad shape and for clashing givens.
 *
 * Run from `dsa/nodejs`: `node algorithms/backtracking/sudokusolver/sudoku-solver.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Sudoku solver ==');
  const puzzle = [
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
  /** @param {ReadonlyArray<readonly number[]>} grid @returns {void} */
  const print = (grid) => grid.forEach((row) => console.log(`  ${row.map((v) => v || '.').join(' ')}`));
  console.log('puzzle (. = empty):');
  print(puzzle);
  // Fill empty cells in row-major order with 1..9; undo (back to 0) on a dead end.
  console.log('solved:');
  print(sudokuSolve(puzzle));
  console.log(`input row 0 afterwards -> ${show(puzzle[0])} (not mutated)`);
  // Edge case: a fully empty grid is valid; the search returns the first solution in its order.
  run('edge case: empty grid, first row of the solution', () => sudokuSolve(Array.from({ length: 9 }, () => Array(9).fill(0)))[0]);
  run('error: 8 rows', () => sudokuSolve(puzzle.slice(0, 8)));
  const clash = puzzle.map((row) => [...row]);
  clash[0][2] = 5; // a second 5 in row 0
  run('error: two 5s in row 0', () => sudokuSolve(clash));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
