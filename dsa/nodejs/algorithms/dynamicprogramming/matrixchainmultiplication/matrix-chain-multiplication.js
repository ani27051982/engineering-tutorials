/**
 * Matrix chain multiplication: the cheapest parenthesization, by interval DP.
 *
 * @module algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} MatrixChainResult
 * @property {number} cost minimum number of scalar multiplications
 * @property {string} parenthesization e.g. `"((A1A2)A3)"`; a single matrix is just `"A1"`
 */

/**
 * Cheapest way to multiply the chain `A1 A2 ... An`, where `Ai` has shape
 * `dims[i-1] x dims[i]` (so `n = dims.length - 1`).
 *
 * `cost[i][j]` = cheapest product of `Ai..Aj`. Splitting after `Ak` costs
 * `cost[i][k] + cost[k+1][j] + dims[i-1] * dims[k] * dims[j]`: the two halves have shapes
 * `dims[i-1] x dims[k]` and `dims[k] x dims[j]`, so `dims[k]` is the shared dimension.
 * Sub-chains are filled by increasing length, so both halves are always ready.
 *
 * Tie-break: for each sub-chain keep the SMALLEST split `k` reaching the minimum
 * (scan `k` upwards, replace only on a strictly smaller cost). Every product of two or more
 * matrices gets exactly one pair of parentheses.
 *
 * Large dimensions: a split that costs more than 2^53 is rounded, but it stays large, so it still
 * loses to an exact cheaper one (in 64-bit integers it could wrap to a small number and win). Only
 * the final minimum has to be exact, and that is checked.
 *
 * Time O(n^3), space O(n^2).
 * @param {readonly number[]} dims positive integers, at least two of them
 * @returns {MatrixChainResult}
 * @throws {RangeError} when `dims` has fewer than 2 entries, a dimension is <= 0, or the minimum
 *   cost is above 2^53 - 1
 */
export function matrixChain(dims) {
  if (dims.length < 2) throw new RangeError(`need at least one matrix (two dimensions), got ${dims.length}`);
  for (const d of dims) {
    if (!Number.isInteger(d) || d <= 0) throw new RangeError(`dimensions must be positive integers, got ${d}`);
  }
  const n = dims.length - 1;
  // 1-based tables of size (n + 1) x (n + 1); cost[i][i] = 0 (a single matrix costs nothing).
  const cost = Array.from({ length: n + 1 }, () => new Array(n + 1).fill(0));
  const split = Array.from({ length: n + 1 }, () => new Array(n + 1).fill(0));
  for (let length = 2; length <= n; length += 1) {
    for (let i = 1; i + length - 1 <= n; i += 1) {
      const j = i + length - 1;
      cost[i][j] = Infinity;
      for (let k = i; k < j; k += 1) {
        const c = cost[i][k] + cost[k + 1][j] + dims[i - 1] * dims[k] * dims[j];
        if (c < cost[i][j]) { // strict: the first (smallest) k wins ties
          cost[i][j] = c;
          split[i][j] = k;
        }
      }
    }
  }
  if (cost[1][n] > Number.MAX_SAFE_INTEGER) throw new RangeError('the minimum cost is above 2^53 - 1, so it is not exact');
  /** @type {(i: number, j: number) => string} */
  const paren = (i, j) => (i === j ? `A${i}` : `(${paren(i, split[i][j])}${paren(split[i][j] + 1, j)})`);
  return { cost: cost[1][n], parenthesization: paren(1, n) };
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link matrixChain}: the cheapest parenthesisation of a three- and a
 * four-matrix chain, a single matrix and the errors for invalid dimensions.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/matrixchainmultiplication/matrix-chain-multiplication.js`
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

  console.log('== Matrix chain multiplication ==');
  // A1 is 10x30, A2 30x5, A3 5x60: (A1A2)A3 costs 1500 + 3000 = 4500, A1(A2A3) costs 27000.
  run('matrixChain([10, 30, 5, 60])', () => matrixChain([10, 30, 5, 60]));
  run('matrixChain([40, 20, 30, 10, 30])', () => matrixChain([40, 20, 30, 10, 30]));
  run('edge case: one matrix [5, 7]', () => matrixChain([5, 7]));
  run('error: [5] (no matrix)', () => matrixChain([5]));
  run('error: a dimension of 0', () => matrixChain([3, 0, 4]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
