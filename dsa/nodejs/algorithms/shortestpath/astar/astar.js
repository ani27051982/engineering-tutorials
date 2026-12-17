/**
 * A* search on a 4-connected grid.
 *
 * @module algorithms/shortestpath/astar/astar
 *
 * @author Animesh Kumar Dubey
 */
import { MinHeap } from '../../graphutil/min-heap.js';

/** Moves in expansion order: up, down, left, right. Each costs 1; no diagonals. */
const MOVES = Object.freeze([[-1, 0], [1, 0], [0, -1], [0, 1]]);

/** Returned when no path exists. */
const NO_PATH = -1;

/**
 * A*: the number of moves on a shortest path from `start` to `goal` through
 * open cells (`.`), avoiding walls (`#`).
 *
 * A* is Dijkstra with a hint. Each cell gets `f = g + h`: `g` is the known cost
 * from the start, `h` an ESTIMATE of the remaining cost. Here h is the
 * Manhattan distance `|r - goalRow| + |c - goalCol|`, which never overestimates
 * on a 4-neighbour unit grid (admissible) and drops by at most 1 per move
 * (consistent). With a consistent h, the first time the goal is popped from
 * the min-heap its g is optimal, and cells that point away from the goal are
 * explored late or never, which is the whole speed-up over Dijkstra.
 *
 * Heap entries can go stale (a cell is pushed again with a smaller g); they
 * are skipped on pop by comparing with the best known g. Heap ties between
 * equal f are broken arbitrarily: only the LENGTH of the path is defined.
 *
 * Rules: start == goal (open) → 0; start or goal ON a wall → -1 (no path,
 * not an error); unreachable goal → -1.
 *
 * Time O(R·C·log(R·C)), space O(R·C) for R rows and C columns.
 * @param {readonly string[]} grid equal-length rows of `.` (open) and `#` (wall); row 0 first
 * @param {readonly [number, number] | readonly number[]} start `[row, col]`
 * @param {readonly [number, number] | readonly number[]} goal `[row, col]`
 * @returns {number} moves on a shortest path, or -1 if there is none
 * @throws {RangeError} if the grid is empty, ragged or has another character,
 *   or `start`/`goal` is outside the grid
 */
export function astarGrid(grid, start, goal) {
  checkGrid(grid);
  const rows = grid.length;
  const cols = grid[0].length;
  for (const [name, cell] of [['start', start], ['goal', goal]]) {
    const [r, c] = cell;
    if (!Number.isInteger(r) || !Number.isInteger(c) || r < 0 || r >= rows || c < 0 || c >= cols) {
      throw new RangeError(`${name} [${cell}] is outside the ${rows}x${cols} grid`);
    }
  }
  const [startRow, startCol] = start;
  const [goalRow, goalCol] = goal;
  if (grid[startRow][startCol] === '#' || grid[goalRow][goalCol] === '#') return NO_PATH;

  /** @type {(r: number, c: number) => number} Manhattan distance to the goal */
  const heuristic = (r, c) => Math.abs(r - goalRow) + Math.abs(c - goalCol);
  const id = (/** @type {number} */ r, /** @type {number} */ c) => r * cols + c;
  const bestG = new Array(rows * cols).fill(Infinity);
  /** @type {MinHeap<[number, number, number]>} values are [g, row, col] */
  const open = new MinHeap();
  bestG[id(startRow, startCol)] = 0;
  open.push(heuristic(startRow, startCol), [0, startRow, startCol]);

  while (open.size() > 0) {
    const [, [g, r, c]] = /** @type {[number, [number, number, number]]} */ (open.pop());
    if (g > bestG[id(r, c)]) continue; // stale: a shorter route to this cell was found later
    if (r === goalRow && c === goalCol) return g;
    for (const [dr, dc] of MOVES) {
      const nr = r + dr;
      const nc = c + dc;
      if (nr < 0 || nr >= rows || nc < 0 || nc >= cols || grid[nr][nc] !== '.') continue;
      if (g + 1 < bestG[id(nr, nc)]) {
        bestG[id(nr, nc)] = g + 1;
        open.push(g + 1 + heuristic(nr, nc), [g + 1, nr, nc]);
      }
    }
  }
  return NO_PATH;
}

/**
 * Throws unless the grid is non-empty, rectangular and made only of `.` and `#`.
 * @param {readonly string[]} grid
 * @returns {void}
 * @throws {RangeError}
 */
function checkGrid(grid) {
  if (grid.length === 0 || grid[0].length === 0) throw new RangeError('grid must have at least one cell');
  for (const row of grid) {
    if (row.length !== grid[0].length) throw new RangeError('grid rows must all have the same length');
    if (!/^[.#]*$/.test(row)) throw new RangeError(`grid rows may contain only '.' and '#', got "${row}"`);
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link astarGrid}: the fewest moves across a small maze (Manhattan
 * heuristic), a walled-off goal, start = goal and the error for a start outside the grid.
 *
 * Run from `dsa/nodejs`: `node algorithms/shortestpath/astar/astar.js`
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

  console.log('== A* on a grid ==');
  const maze = [
    '.....',
    '.###.',
    '...#.',
    '.#...',
  ];
  maze.forEach((row) => console.log(`  ${row}`));
  // f = g (moves so far) + h (Manhattan distance to the goal): h never overestimates, so the
  // first time the goal is popped its g is optimal.
  run('astarGrid(maze, [0, 0], [3, 4])', () => astarGrid(maze, [0, 0], [3, 4]));
  run('astarGrid(maze, [2, 0], [0, 4])', () => astarGrid(maze, [2, 0], [0, 4]));
  run('goal walled off (no path)', () => astarGrid(['.#.', '##.', '...'], [0, 0], [2, 2]));
  run('edge case: start equals goal', () => astarGrid(maze, [0, 0], [0, 0]));
  run('error: start [9, 9] outside the grid', () => astarGrid(maze, [9, 9], [0, 0]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
