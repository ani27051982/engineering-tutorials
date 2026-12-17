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
