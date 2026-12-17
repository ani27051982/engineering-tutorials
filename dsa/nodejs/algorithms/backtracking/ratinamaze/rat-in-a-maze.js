/**
 * Rat in a maze: every simple path from the top-left to the bottom-right cell, by backtracking.
 *
 * @module algorithms/backtracking/ratinamaze/rat-in-a-maze
 *
 * @author Animesh Kumar Dubey
 */

/** Moves in the order they are tried; the letters are alphabetical, so paths come out sorted. */
const MOVES = /** @type {const} */ ([['D', 1, 0], ['L', 0, -1], ['R', 0, 1], ['U', -1, 0]]);

/**
 * Every simple path from `(0, 0)` to `(rows-1, cols-1)` through open cells (value 1), as move
 * strings over `D` (down), `L`, `R`, `U` (up). A cell is used at most once per path: it is marked
 * on entry and unmarked on exit, so other paths may use it later.
 * A blocked start or end gives `[]`; a 1x1 open grid gives `[""]` (the empty path).
 * Rectangular grids are fine.
 *
 * Time O(4^(rows·cols)) worst case (the number of simple paths can be exponential),
 * space O(rows·cols) for the marks and the recursion. Does not mutate `grid`.
 * @param {ReadonlyArray<readonly number[]>} grid non-empty rectangle of 0/1
 * @returns {string[]} all paths, sorted ascending
 * @throws {RangeError} on an empty grid or first row, ragged rows, or a value other than 0/1
 */
export function ratInMaze(grid) {
  if (grid.length === 0 || grid[0].length === 0) throw new RangeError('grid must be non-empty');
  const rows = grid.length;
  const cols = grid[0].length;
  if (grid.some((row) => row.length !== cols)) throw new RangeError('grid rows must all have the same length');
  for (const row of grid) {
    for (const v of row) if (v !== 0 && v !== 1) throw new RangeError(`cells must be 0 or 1, got ${v}`);
  }
  /** @type {string[]} */
  const out = [];
  if (grid[0][0] !== 1 || grid[rows - 1][cols - 1] !== 1) return out;

  const seen = Array.from({ length: rows }, () => new Array(cols).fill(false));
  /** @type {string[]} */
  const path = [];
  /**
   * @param {number} r
   * @param {number} c
   */
  const go = (r, c) => {
    if (r === rows - 1 && c === cols - 1) {
      out.push(path.join(''));
      return;
    }
    seen[r][c] = true;
    for (const [name, dr, dc] of MOVES) {
      const nr = r + dr;
      const nc = c + dc;
      if (nr >= 0 && nr < rows && nc >= 0 && nc < cols && grid[nr][nc] === 1 && !seen[nr][nc]) {
        path.push(name);
        go(nr, nc);
        path.pop();
      }
    }
    seen[r][c] = false; // unmark: a different path may pass through this cell
  };
  go(0, 0);
  return out.sort(); // already sorted by the D, L, R, U order; sorting makes it explicit
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link ratInMaze}: every path through a small maze as D/L/R/U moves, a
 * blocked exit, a 1x1 maze and the errors for an empty or invalid grid.
 *
 * Run from `dsa/nodejs`: `node algorithms/backtracking/ratinamaze/rat-in-a-maze.js`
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

  console.log('== Rat in a maze ==');
  const maze = [
    [1, 0, 0, 0],
    [1, 1, 0, 1],
    [1, 1, 0, 0],
    [0, 1, 1, 1],
  ];
  maze.forEach((row) => console.log(`  ${row.join(' ')}`));
  // Mark a cell on entry and unmark it on exit, so a path never revisits a cell but other
  // paths still can.
  run('ratInMaze(maze) (all paths, sorted)', () => ratInMaze(maze));
  run('exit blocked', () => ratInMaze([[1, 1], [1, 0]]));
  run('edge case: 1x1 open grid (the empty path)', () => ratInMaze([[1]]));
  run('error: empty grid', () => ratInMaze([]));
  run('error: a cell with value 2', () => ratInMaze([[1, 2]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
