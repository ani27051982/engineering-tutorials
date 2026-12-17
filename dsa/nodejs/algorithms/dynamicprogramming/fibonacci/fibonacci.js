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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link fibonacciMemo}, {@link fibonacciBottomUp} and {@link fibonacci}: the
 * first numbers, both methods agreeing, the exactness limit and the error just past it.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/fibonacci/fibonacci.js`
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

  console.log('== Fibonacci (memoised and bottom-up) ==');
  run('fibonacci(0..10)', () => Array.from({ length: 11 }, (_, n) => fibonacci(n)));
  // Same answer two ways: top-down caches each n; bottom-up keeps only the last two values.
  run('fibonacciMemo(50), fibonacciBottomUp(50)', () => [fibonacciMemo(50), fibonacciBottomUp(50)]);
  run(`edge case: fibonacci(${MAX_SAFE_FIBONACCI_N}) (largest exact in a JS number)`, () => fibonacci(MAX_SAFE_FIBONACCI_N));
  // fib(79) > 2^53 would silently lose precision, so the lesson refuses it (use BigInt instead).
  run(`error: fibonacci(${MAX_SAFE_FIBONACCI_N + 1})`, () => fibonacci(MAX_SAFE_FIBONACCI_N + 1));
  run('error: fibonacciMemo(-1)', () => fibonacciMemo(-1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
