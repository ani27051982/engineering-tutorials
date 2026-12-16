/**
 * Dynamic programming: solve each overlapping sub-problem once and reuse it.
 *
 * Two styles are shown:
 * - top-down (memoization): the natural recursion plus a cache;
 * - bottom-up (tabulation): fill a table from the smallest sub-problem upward.
 *   No recursion, so no stack-depth limit, and often less memory.
 *
 * @module algorithms/dynamicprogramming/dynamic-programming
 */

/**
 * Largest `n` whose Fibonacci number is still exact in a JavaScript `number`
 * (fib(78) < 2^53 <= fib(79)). Use BigInt beyond that.
 */
export const MAX_SAFE_FIBONACCI_N = 78;

/**
 * @param {number} n
 */
function checkFibonacciArgument(n) {
  if (!Number.isInteger(n) || n < 0 || n > MAX_SAFE_FIBONACCI_N) {
    throw new RangeError(`n must be an integer in 0..${MAX_SAFE_FIBONACCI_N}, got ${n}`);
  }
}

/**
 * n-th Fibonacci number, top-down with memoization.
 * Without the cache the recursion is O(phi^n); with it each n is computed once.
 * Time O(n), space O(n) (cache + recursion depth).
 * @param {number} n integer in `0 .. 78`
 * @returns {number}
 * @throws {RangeError} if `n` is out of range
 */
export function fibonacciMemo(n) {
  checkFibonacciArgument(n);
  /** @type {Map<number, number>} */
  const memo = new Map([[0, 0], [1, 1]]);
  /** @param {number} k */
  const fib = (k) => {
    const cached = memo.get(k);
    if (cached !== undefined) return cached;
    const value = fib(k - 1) + fib(k - 2);
    memo.set(k, value);
    return value;
  };
  return fib(n);
}

/**
 * n-th Fibonacci number, bottom-up keeping only the last two values.
 * Time O(n), space O(1).
 * @param {number} n integer in `0 .. 78`
 * @returns {number}
 * @throws {RangeError} if `n` is out of range
 */
export function fibonacciBottomUp(n) {
  checkFibonacciArgument(n);
  let previous = 0; // fib(i)
  let current = 1; // fib(i + 1)
  for (let i = 0; i < n; i += 1) {
    [previous, current] = [current, previous + current];
  }
  return previous;
}

/** Default Fibonacci implementation (bottom-up). */
export const fibonacci = fibonacciBottomUp;

/**
 * Minimum number of coins summing to `amount` (unlimited coins of each value).
 * `best[x]` = fewest coins for amount x; `best[x] = 1 + min(best[x - c])`.
 * Greedy (largest coin first) is WRONG in general: coins [1, 3, 4], amount 6 → greedy 3, optimal 2.
 * Time O(amount * coins.length), space O(amount).
 * @param {readonly number[]} coins positive integers
 * @param {number} amount non-negative integer
 * @returns {number} minimum coin count, or -1 if the amount cannot be made
 * @throws {RangeError} on a negative amount or a non-positive coin
 */
export function coinChange(coins, amount) {
  if (!Number.isInteger(amount) || amount < 0) throw new RangeError(`amount must be a non-negative integer, got ${amount}`);
  for (const c of coins) {
    if (!Number.isInteger(c) || c <= 0) throw new RangeError(`coins must be positive integers, got ${c}`);
  }
  // `amount + 1` acts as infinity: no solution can use more than `amount` coins (of value >= 1).
  const impossible = amount + 1;
  const best = new Array(amount + 1).fill(impossible);
  best[0] = 0;
  for (let x = 1; x <= amount; x += 1) {
    for (const c of coins) {
      if (c <= x && best[x - c] + 1 < best[x]) best[x] = best[x - c] + 1;
    }
  }
  return best[amount] > amount ? -1 : best[amount];
}

/**
 * Length of the longest common subsequence of two strings.
 * `table[i][j]` = LCS of the first i chars of a and the first j chars of b.
 * Time O(|a| * |b|), space O(|a| * |b|) (one row would suffice; the full table is easier to read).
 * Strings are compared by UTF-16 code unit, like `a[i]`.
 * @param {string} a
 * @param {string} b
 * @returns {number}
 */
export function lcs(a, b) {
  const table = Array.from({ length: a.length + 1 }, () => new Array(b.length + 1).fill(0));
  for (let i = 1; i <= a.length; i += 1) {
    for (let j = 1; j <= b.length; j += 1) {
      table[i][j] = a[i - 1] === b[j - 1]
        ? table[i - 1][j - 1] + 1
        : Math.max(table[i - 1][j], table[i][j - 1]);
    }
  }
  return table[a.length][b.length];
}

/**
 * 0/1 knapsack: maximum total value with total weight <= capacity, each item used at most once.
 * One-dimensional table `best[c]`; capacities are scanned from HIGH to LOW so that
 * `best[c - w]` still refers to the previous item row (scanning upward would let an
 * item be taken twice, which solves the *unbounded* knapsack instead).
 * Time O(n * capacity), space O(capacity).
 * @param {readonly number[]} weights non-negative integers
 * @param {readonly number[]} values same length as `weights`
 * @param {number} capacity non-negative integer
 * @returns {number}
 * @throws {RangeError} if the arrays differ in length or capacity/weights are invalid
 */
export function knapsack(weights, values, capacity) {
  if (weights.length !== values.length) throw new RangeError('weights and values must have the same length');
  if (!Number.isInteger(capacity) || capacity < 0) throw new RangeError(`capacity must be a non-negative integer, got ${capacity}`);
  const best = new Array(capacity + 1).fill(0);
  weights.forEach((w, item) => {
    if (!Number.isInteger(w) || w < 0) throw new RangeError(`weights must be non-negative integers, got ${w}`);
    for (let c = capacity; c >= w; c -= 1) {
      best[c] = Math.max(best[c], best[c - w] + values[item]);
    }
  });
  return best[capacity];
}
