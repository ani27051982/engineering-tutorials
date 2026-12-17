# Fibonacci (memoized and bottom-up)

`fib(0) = 0`, `fib(1) = 1`, `fib(n) = fib(n-1) + fib(n-2)`. The plain recursion
recomputes the same values exponentially often, which makes Fibonacci the
standard first example of dynamic programming in both styles.

File: [`fibonacci.js`](fibonacci.js) · API: `fibonacciMemo(n)`, `fibonacciBottomUp(n)`,
`fibonacci` (= bottom-up), `MAX_SAFE_FIBONACCI_N` (78)

## How it works
- **Top-down (memoization):** write the recursion, but look each `k` up in a `Map`
  first and store every computed value. Each `k` is computed once.
- **Bottom-up (tabulation):** start from `fib(0), fib(1)` and step forward `n` times,
  keeping only the last two values.

## Complexity
| Function | Time | Space |
|---|---|---|
| `fibonacciMemo` | O(n) | O(n) cache + recursion depth |
| `fibonacciBottomUp` | O(n) | O(1) |
| naive recursion (not provided) | O(phi^n) | O(n) |

`n` must be an integer in `0 .. 78`: fib(78) is the largest Fibonacci number a
JavaScript `number` holds exactly (fib(79) > 2^53). Otherwise `RangeError`.

## When to use it
- Bottom-up whenever the order of sub-problems is obvious: no recursion, no stack limit.
- Memoization when only some sub-problems are needed or the order is awkward to write down.

## Usage
```js
import { fibonacci, fibonacciMemo } from './fibonacci.js';

fibonacci(70);       // 190392490709135
fibonacciMemo(10);   // 55
```

## Common mistakes
- Plain recursion: fib(50) takes minutes.
- Going past fib(78) with `number`: the last digits are silently wrong (use `BigInt`).
- A memo cache declared inside the recursive function: it is recreated on every call and caches nothing.

## How to run
`fibonacci.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/fibonacci/fibonacci.js
```
