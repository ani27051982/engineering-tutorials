/**
 * N-Queens by backtracking: one queen per row, O(1) attack checks with column and diagonal flags.
 *
 * @module algorithms/backtracking/nqueens/n-queens
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {number} n
 * @throws {RangeError} unless `n` is a non-negative integer
 */
function checkBoardSize(n) {
  if (!Number.isInteger(n) || n < 0) throw new RangeError(`n must be a non-negative integer, got ${n}`);
}

/**
 * Runs the backtracking search and calls `onSolution(columns)` for each full placement.
 *
 * Invariant: rows `0..row-1` hold one queen each and no two attack. For row `row` we try
 * columns `0..n-1` in order; a column is free when no queen uses it, its `\` diagonal
 * (`row - col` constant) or its `/` diagonal (`row + col` constant). Three boolean arrays make
 * each check O(1). Trying columns in increasing order yields solutions in lexicographic order.
 * @param {number} n
 * @param {(columns: readonly number[]) => void} onSolution called with the LIVE array: copy it to keep it
 */
function search(n, onSolution) {
  const columns = [];
  const colUsed = new Array(n).fill(false);
  const diagUsed = new Array(2 * n).fill(false); // index row - col + n
  const antiUsed = new Array(2 * n).fill(false); // index row + col
  /** @param {number} row */
  const place = (row) => {
    if (row === n) {
      onSolution(columns);
      return;
    }
    for (let col = 0; col < n; col += 1) {
      if (colUsed[col] || diagUsed[row - col + n] || antiUsed[row + col]) continue;
      colUsed[col] = diagUsed[row - col + n] = antiUsed[row + col] = true;
      columns.push(col);
      place(row + 1);
      columns.pop(); // undo: the board is exactly as before this choice
      colUsed[col] = diagUsed[row - col + n] = antiUsed[row + col] = false;
    }
  };
  place(0);
}

/**
 * Every way to place `n` non-attacking queens on an `n x n` board. Each solution lists the
 * queen's column for row 0, 1, ...; solutions come in lexicographic order.
 * `n = 0` has exactly one solution, the empty board `[]`; `n = 2` and `n = 3` have none.
 *
 * Time O(n!) in the worst case (far less in practice thanks to pruning), space O(n) for the
 * search plus the output.
 * @param {number} n board size >= 0
 * @returns {number[][]}
 * @throws {RangeError} if `n` is negative or not an integer
 */
export function nQueensSolutions(n) {
  checkBoardSize(n);
  /** @type {number[][]} */
  const solutions = [];
  search(n, (columns) => solutions.push([...columns]));
  return solutions;
}

/**
 * Number of N-Queens solutions (1, 1, 0, 0, 2, 10, 4, 40, 92 for n = 0..8), counted without
 * storing them. Same search as {@link nQueensSolutions}: time O(n!) worst case, space O(n).
 * @param {number} n board size >= 0
 * @returns {number}
 * @throws {RangeError} if `n` is negative or not an integer
 */
export function nQueensCount(n) {
  checkBoardSize(n);
  let count = 0;
  search(n, () => { count += 1; });
  return count;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link nQueensSolutions} and {@link nQueensCount}: the two 4-queens boards
 * drawn out, the counts for n = 0..8, the boards with no solution and the error for negative n.
 *
 * Run from `dsa/nodejs`: `node algorithms/backtracking/nqueens/n-queens.js`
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

  console.log('== N-Queens ==');
  // Each solution lists the queen's column for rows 0, 1, 2, ...
  for (const solution of nQueensSolutions(4)) {
    console.log(`n = 4 solution ${show(solution)}:`);
    for (const col of solution) console.log(`  ${'. '.repeat(col)}Q ${'. '.repeat(4 - col - 1)}`.trimEnd());
  }
  run('nQueensCount(0..8)', () => Array.from({ length: 9 }, (_, n) => nQueensCount(n)));
  // n = 2 and n = 3 have no solution; n = 0 has one, the empty board.
  run('edge case: nQueensSolutions(3), nQueensSolutions(0)', () => [nQueensSolutions(3), nQueensSolutions(0)]);
  run('error: nQueensCount(-1)', () => nQueensCount(-1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
