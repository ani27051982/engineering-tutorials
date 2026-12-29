/**
 * Strassen's matrix multiplication: seven recursive products instead of eight.
 *
 * @module algorithms/divideandconquer/strassen/strassen
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {ReadonlyArray<readonly number[]>} m
 * @param {string} name used in the error message
 * @throws {RangeError} if `m` is empty, has an empty first row, or is ragged
 */
function checkMatrix(m, name) {
  if (m.length === 0 || m[0].length === 0) throw new RangeError(`${name} must be a non-empty matrix`);
  if (m.some((row) => row.length !== m[0].length)) throw new RangeError(`${name} has rows of different lengths`);
}

/**
 * Returns `v`, or throws when it is past the range in which doubles hold every integer.
 *
 * Strassen needs this more than the naive product does: it multiplies SUMS of entries and lets
 * large terms cancel, so an intermediate value can be rounded although the true answer is small.
 * @param {number} v
 * @returns {number}
 */
function exact(v) {
  if (Math.abs(v) > Number.MAX_SAFE_INTEGER) throw new RangeError('an intermediate value is above 2^53 - 1, so the product would not be exact');
  return v;
}

/** @type {(x: number[][], y: number[][]) => number[][]} */
const add = (x, y) => x.map((row, i) => row.map((v, j) => exact(v + y[i][j])));
/** @type {(x: number[][], y: number[][]) => number[][]} */
const sub = (x, y) => x.map((row, i) => row.map((v, j) => exact(v - y[i][j])));

/**
 * The `h x h` quadrant of `m` at block row `r`, block column `c` (each 0 or 1).
 * @param {number[][]} m
 * @param {number} r
 * @param {number} c
 * @param {number} h
 * @returns {number[][]}
 */
function quadrant(m, r, c, h) {
  return m.slice(r * h, (r + 1) * h).map((row) => row.slice(c * h, (c + 1) * h));
}

/**
 * Strassen product of two square matrices whose size is a power of two.
 * @param {number[][]} x
 * @param {number[][]} y
 * @returns {number[][]}
 */
function multiplySquare(x, y) {
  const n = x.length;
  if (n === 1) return [[exact(x[0][0] * y[0][0]) + 0]]; // base case: plain scalar product; + 0 turns -0 into 0
  const h = n / 2;
  const [a11, a12, a21, a22] = [quadrant(x, 0, 0, h), quadrant(x, 0, 1, h), quadrant(x, 1, 0, h), quadrant(x, 1, 1, h)];
  const [b11, b12, b21, b22] = [quadrant(y, 0, 0, h), quadrant(y, 0, 1, h), quadrant(y, 1, 0, h), quadrant(y, 1, 1, h)];
  // Seven products of half-size matrices (the naive block method needs eight).
  const m1 = multiplySquare(add(a11, a22), add(b11, b22));
  const m2 = multiplySquare(add(a21, a22), b11);
  const m3 = multiplySquare(a11, sub(b12, b22));
  const m4 = multiplySquare(a22, sub(b21, b11));
  const m5 = multiplySquare(add(a11, a12), b22);
  const m6 = multiplySquare(sub(a21, a11), add(b11, b12));
  const m7 = multiplySquare(sub(a12, a22), add(b21, b22));
  const c11 = add(sub(add(m1, m4), m5), m7);
  const c12 = add(m3, m5);
  const c21 = add(m2, m4);
  const c22 = add(add(sub(m1, m2), m3), m6);
  return [
    ...c11.map((row, i) => [...row, ...c12[i]]),
    ...c21.map((row, i) => [...row, ...c22[i]]),
  ];
}

/**
 * Integer matrix product `a x b` (shape rows(a) x cols(b)) computed with Strassen's seven
 * products M1..M7.
 *
 * Both operands are zero-padded to `s x s`, where `s` is the smallest power of two
 * `>= max(rows(a), cols(a), cols(b))`, so every split produces four equal quadrants. The recursion
 * goes all the way down to 1x1 (no cut-over to the naive product: this is a lesson, not a tuned
 * library; real implementations switch to the naive method below ~64x64). The padded result is
 * cut back to rows(a) x cols(b).
 *
 * Time O(s^log2(7)) ≈ O(s^2.81), space O(s^2) per recursion level. Does not mutate the inputs.
 * Values must stay within ±2^53 for exact results.
 * @param {ReadonlyArray<readonly number[]>} a
 * @param {ReadonlyArray<readonly number[]>} b
 * @returns {number[][]}
 * @throws {RangeError} on an empty or ragged matrix, when cols(a) !== rows(b), or when an
 *   intermediate value is above 2^53 - 1 (it would be rounded)
 */
export function strassen(a, b) {
  checkMatrix(a, 'a');
  checkMatrix(b, 'b');
  if (a[0].length !== b.length) {
    throw new RangeError(`inner dimensions differ: a is ${a.length}x${a[0].length}, b is ${b.length}x${b[0].length}`);
  }
  let size = 1;
  while (size < Math.max(a.length, a[0].length, b[0].length)) size *= 2;
  /** @type {(m: ReadonlyArray<readonly number[]>) => number[][]} */
  const pad = (m) => Array.from({ length: size }, (_, i) => (
    Array.from({ length: size }, (_unused, j) => (i < m.length && j < m[i].length ? m[i][j] : 0))
  ));
  const full = multiplySquare(pad(a), pad(b));
  return full.slice(0, a.length).map((row) => row.slice(0, b[0].length));
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link strassen}: a 2x2 product (the seven products M1..M7 once), a
 * non-square product padded to a power of two, a 1x1 product and the shape errors.
 *
 * Run from `dsa/nodejs`: `node algorithms/divideandconquer/strassen/strassen.js`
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

  console.log("== Strassen's matrix multiplication ==");
  run('strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]])', () => strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]));
  // 2x3 times 3x2: both are zero-padded to 4x4, multiplied, then cut back to 2x2.
  run('strassen(2x3, 3x2)', () => strassen([[1, 2, 3], [4, 5, 6]], [[7, 8], [9, 10], [11, 12]]));
  run('edge case: 1x1', () => strassen([[3]], [[4]]));
  run('error: inner dimensions differ (2x2 times 3x1)', () => strassen([[1, 2], [3, 4]], [[1], [2], [3]]));
  run('error: ragged matrix', () => strassen([[1, 2], [3]], [[1], [2]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
