/**
 * Fibonacci numbers, the "hello world" of dynamic programming, in both styles:
 * top-down (memoization) and bottom-up (tabulation).
 *
 * @module algorithms/dynamicprogramming/fibonacci/fibonacci
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest `n` whose Fibonacci number is still exact in a JavaScript `number`
 * (fib(78) < 2^53 <= fib(79)). Use BigInt beyond that.
 */
export const MAX_SAFE_FIBONACCI_N = 78;

/**
 * @param {number} n
 * @throws {RangeError} if `n` is not an integer in `0 .. MAX_SAFE_FIBONACCI_N`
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
