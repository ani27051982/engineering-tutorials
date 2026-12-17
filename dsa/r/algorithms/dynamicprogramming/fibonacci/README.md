# Fibonacci, two ways (R)

File: [`fibonacci.R`](fibonacci.R) · functions `fibonacci(n)`,
`fibonacci_memo(n)`, `fibonacci_bottom_up(n)`

## What it is
`fib(0) = 0`, `fib(1) = 1`, `fib(n) = fib(n - 1) + fib(n - 2)`. The classic
first dynamic programming example, written in both DP styles.

## How it works
* **Top-down (memoization)** `fibonacci_memo`: write the natural recursion,
  but store each `fib(k)` in an environment the first time it is computed and
  return the stored value afterwards. Every k is computed once.
* **Bottom-up (tabulation)** `fibonacci_bottom_up`: start from `fib(0)`,
  `fib(1)` and roll forward. Only the last two values are needed, so the
  table shrinks to two variables.
* `fibonacci` is the default entry point (bottom-up).

## Complexity
| Function | Time | Space |
|---|---|---|
| `fibonacci_memo(n)` | O(n) | O(n) (memo + recursion depth n) |
| `fibonacci_bottom_up(n)` | O(n) | O(1) |
| plain recursion (for comparison) | O(1.6ⁿ) | O(n) |

## When to use it
As the template for any DP: first find the recurrence, then decide between
memoizing it (easy to write, only computes needed states) and filling a
table (no recursion limit, often less memory).

## API
Each function takes a non-negative whole `n` and returns a double;
negative or fractional `n` → `tutorial_value_error`.

## Usage
```r
source("load_all.R")
fibonacci(10)        # 55
fibonacci(70)        # 190392490709135 (exact)
fibonacci_memo(30)   # 832040
```

## R notes
R integers are 32-bit and become `NA` past 2,147,483,647. Results are
doubles, exact for whole numbers up to 2^53: `fib(70)` fits, `fib(79)` does
not. `fibonacci_memo` recurses n deep, so keep n small.

## Common mistakes
* Plain recursion: `fib(40)` takes hundreds of millions of calls.
* Integer arithmetic (`1L`) overflowing to `NA`.
* An off-by-one base case (`fib(1) = 1`, `fib(2) = 1`, not `fib(0) = 1`).

## How to run
[`fibonacci.R`](fibonacci.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/fibonacci/fibonacci.R
```
