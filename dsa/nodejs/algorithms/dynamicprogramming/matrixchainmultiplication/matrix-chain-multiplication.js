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
 * Time O(n^3), space O(n^2).
 * @param {readonly number[]} dims positive integers, at least two of them
 * @returns {MatrixChainResult}
 * @throws {RangeError} when `dims` has fewer than 2 entries or a dimension is <= 0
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
  /** @type {(i: number, j: number) => string} */
  const paren = (i, j) => (i === j ? `A${i}` : `(${paren(i, split[i][j])}${paren(split[i][j] + 1, j)})`);
  return { cost: cost[1][n], parenthesization: paren(1, n) };
}
