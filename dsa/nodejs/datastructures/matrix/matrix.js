/**
 * Immutable integer matrix stored as a list of rows, with the classic
 * operations: add, multiply, transpose, rotate 90° clockwise, spiral order and
 * the "staircase" search in a matrix whose rows and columns are sorted.
 *
 * A VALID matrix is `[]` (0 x 0) or a non-empty list of non-empty rows that all
 * have the same length. `[[]]` and ragged rows are rejected as soon as the
 * input is read (the constructor validates), so no operation ever sees a bad
 * shape. Every operation returns a NEW matrix; the stored rows are private copies.
 *
 * Notation: the matrix is m x n (m rows, n columns); `a[i][j]` is row i, column j.
 *
 * @module datastructures/matrix/matrix
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Immutable m x n matrix.
 *
 * | operation                          | time      |
 * |------------------------------------|-----------|
 * | fromRows / toRows                  | O(mn)     |
 * | add / transpose / rotateClockwise  | O(mn)     |
 * | spiralOrder                        | O(mn)     |
 * | multiply (m x k by k x n)          | O(mnk)    |
 * | searchSorted                       | O(m + n)  |
 *
 * Strassen's faster multiplication lives in `algorithms/divideandconquer`.
 */
export class Matrix {
  /** @type {number[][]} */
  #rows;

  /**
   * Validates and copies a list of rows. O(mn).
   * @param {ReadonlyArray<ReadonlyArray<number>>} rows
   * @throws {RangeError} for `[[]]`, ragged rows, or anything that is not a list of lists
   */
  constructor(rows) {
    if (!Array.isArray(rows)) throw new RangeError('a matrix is a list of rows');
    if (rows.length > 0) {
      const width = Array.isArray(rows[0]) ? rows[0].length : -1;
      if (width <= 0) throw new RangeError('rows must be non-empty lists ([[]] is not a matrix)');
      for (const row of rows) {
        if (!Array.isArray(row) || row.length !== width) throw new RangeError('all rows must have the same length');
      }
    }
    // Private copy: later changes to the caller's arrays cannot reach this matrix.
    this.#rows = rows.map((row) => [...row]);
  }

  /**
   * Same as `new Matrix(rows)`; reads well in a chain:
   * `Matrix.fromRows(a).multiply(Matrix.fromRows(b))`. O(mn).
   * @param {ReadonlyArray<ReadonlyArray<number>>} rows
   * @returns {Matrix}
   * @throws {RangeError} for `[[]]` or ragged rows
   */
  static fromRows(rows) {
    return new Matrix(rows);
  }

  /**
   * An m x n matrix of zeros (`[]` when either size is 0). O(mn).
   * @param {number} m
   * @param {number} n
   * @returns {Matrix}
   */
  static zeros(m, n) {
    if (m === 0 || n === 0) return new Matrix([]);
    return new Matrix(Array.from({ length: m }, () => new Array(n).fill(0)));
  }

  /**
   * Number of rows (m). O(1).
   * @returns {number}
   */
  rowCount() {
    return this.#rows.length;
  }

  /**
   * Number of columns (n); 0 for the 0 x 0 matrix. O(1).
   * @returns {number}
   */
  columnCount() {
    return this.#rows.length === 0 ? 0 : this.#rows[0].length;
  }

  /**
   * Entry at row `i`, column `j`. O(1).
   * @param {number} i
   * @param {number} j
   * @returns {number}
   * @throws {RangeError} if out of range
   */
  get(i, j) {
    if (!Number.isInteger(i) || !Number.isInteger(j) || i < 0 || j < 0 || i >= this.rowCount() || j >= this.columnCount()) {
      throw new RangeError(`entry (${i}, ${j}) out of range for a ${this.rowCount()} x ${this.columnCount()} matrix`);
    }
    return this.#rows[i][j];
  }

  /**
   * Copy of the rows (a 0 x 0 matrix gives `[]`). O(mn).
   * @returns {number[][]}
   */
  toRows() {
    return this.#rows.map((row) => [...row]);
  }

  /**
   * Element-wise sum. O(mn).
   * @param {Matrix} other
   * @returns {Matrix}
   * @throws {RangeError} if the shapes differ
   */
  add(other) {
    if (this.rowCount() !== other.rowCount() || this.columnCount() !== other.columnCount()) {
      throw new RangeError(`cannot add ${this.#shape()} and ${other.#shape()}`);
    }
    return new Matrix(this.#rows.map((row, i) => row.map((x, j) => x + other.#rows[i][j])));
  }

  /**
   * Matrix product: (m x k) times (k x n) gives m x n, with
   * `out[i][j] = sum over t of a[i][t] * b[t][j]`. The INNER dimensions must
   * agree (columns of this = rows of other); `[] x []` is `[]`. O(mnk).
   *
   * The loop order i, t, j walks both `a[i]` and `b[t]` row by row, which is
   * friendlier to the CPU cache than the textbook i, j, t order.
   *
   * @param {Matrix} other
   * @returns {Matrix}
   * @throws {RangeError} if `columnCount() !== other.rowCount()`
   */
  multiply(other) {
    const [m, k, n] = [this.rowCount(), this.columnCount(), other.columnCount()];
    if (k !== other.rowCount()) {
      throw new RangeError(`cannot multiply ${this.#shape()} by ${other.#shape()}: inner dimensions differ`);
    }
    const out = Matrix.zeros(m, n).#rows;
    for (let i = 0; i < m; i += 1) {
      for (let t = 0; t < k; t += 1) {
        const factor = this.#rows[i][t];
        const otherRow = other.#rows[t];
        for (let j = 0; j < n; j += 1) out[i][j] += factor * otherRow[j];
      }
    }
    return new Matrix(out);
  }

  /**
   * Transpose: m x n becomes n x m with `out[j][i] = a[i][j]`. O(mn).
   * @returns {Matrix}
   */
  transpose() {
    const [m, n] = [this.rowCount(), this.columnCount()];
    return new Matrix(Array.from({ length: n }, (_, j) => Array.from({ length: m }, (_, i) => this.#rows[i][j])));
  }

  /**
   * NEW matrix rotated 90° clockwise: m x n becomes n x m with
   * `out[j][m - 1 - i] = a[i][j]`. Equivalently: transpose, then reverse each
   * row. (The in-place "rotate by layers" trick only works for square
   * matrices; a rectangular one must swap its dimensions.) O(mn).
   * @returns {Matrix}
   */
  rotateClockwise() {
    const [m, n] = [this.rowCount(), this.columnCount()];
    return new Matrix(Array.from({ length: n }, (_, j) => Array.from({ length: m }, (_, i) => this.#rows[m - 1 - i][j])));
  }

  /**
   * Entries in clockwise spiral order from the top-left: top row left to
   * right, right column down, bottom row right to left, left column up, then
   * the same one layer further in. Four shrinking bounds track the unvisited
   * rectangle. When only one row (or one column) is left, it must be walked
   * ONCE: the "bottom row" and "left column" legs are skipped then, otherwise
   * its entries would be emitted twice. O(mn).
   * @returns {number[]}
   */
  spiralOrder() {
    const a = this.#rows;
    const out = [];
    let [top, bottom, left, right] = [0, this.rowCount() - 1, 0, this.columnCount() - 1];
    while (top <= bottom && left <= right) {
      for (let j = left; j <= right; j += 1) out.push(a[top][j]);
      for (let i = top + 1; i <= bottom; i += 1) out.push(a[i][right]);
      if (top < bottom) for (let j = right - 1; j >= left; j -= 1) out.push(a[bottom][j]);
      if (left < right) for (let i = bottom - 1; i > top; i -= 1) out.push(a[i][left]);
      top += 1;
      bottom -= 1;
      left += 1;
      right -= 1;
    }
    return out;
  }

  /**
   * Finds `target` in a matrix whose rows AND columns are ascending, with the
   * staircase walk: start at the top-right corner; equal → found; current
   * larger than the target → the whole column below is larger too, move LEFT;
   * smaller → the whole row to the left is smaller too, move DOWN. Every step
   * discards a row or a column, so at most m + n steps. Returns the FIRST
   * position this walk meets (the canonical answer when the target repeats).
   * O(m + n).
   * @param {number} target
   * @returns {[number, number]} `[row, column]`, or `[-1, -1]` if absent
   */
  searchSorted(target) {
    let i = 0;
    let j = this.columnCount() - 1;
    while (i < this.rowCount() && j >= 0) {
      const current = this.#rows[i][j];
      if (current === target) return [i, j];
      if (current > target) j -= 1;
      else i += 1;
    }
    return [-1, -1];
  }

  /** @returns {string} e.g. "2 x 3" */
  #shape() {
    return `${this.rowCount()} x ${this.columnCount()}`;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link Matrix}: addition, multiplication, transpose, clockwise rotation,
 * spiral order, the staircase search in a sorted matrix, and the shape errors.
 *
 * Run from `dsa/nodejs`: `node datastructures/matrix/matrix.js`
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

  console.log('== Matrix ==');
  const a = Matrix.fromRows([[1, 2, 3], [4, 5, 6]]);
  const b = Matrix.fromRows([[7, 8], [9, 10], [11, 12]]);
  console.log(`a = ${show(a.toRows())} (${a.rowCount()} x ${a.columnCount()})`);
  console.log(`b = ${show(b.toRows())}`);
  run('a.add(a)', () => a.add(a).toRows());
  // (2 x 3) times (3 x 2) = 2 x 2: entry (i, j) is row i of a dotted with column j of b.
  run('a.multiply(b)', () => a.multiply(b).toRows());
  run('a.transpose()', () => a.transpose().toRows());
  run('a.rotateClockwise()', () => a.rotateClockwise().toRows());
  const square = Matrix.fromRows([[1, 2, 3], [4, 5, 6], [7, 8, 9]]);
  run('spiralOrder() of 1..9', () => square.spiralOrder());
  // Rows and columns ascend: start top-right, go left if too big, down if too small.
  const sorted = Matrix.fromRows([[1, 4, 7], [2, 5, 8], [3, 6, 9]]);
  run('searchSorted(6), searchSorted(10)', () => [sorted.searchSorted(6), sorted.searchSorted(10)]);
  run('edge case: Matrix.zeros(2, 2)', () => Matrix.zeros(2, 2).toRows());
  run('a.add(b) (shapes differ)', () => a.add(b));
  run('a.multiply(a) (2 x 3 times 2 x 3)', () => a.multiply(a));
  run('Matrix.fromRows([[1, 2], [3]]) (ragged)', () => Matrix.fromRows([[1, 2], [3]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
