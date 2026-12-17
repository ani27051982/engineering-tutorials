# Fibonacci (memoised and bottom-up)

## What it is
F(0) = 0, F(1) = 1, F(n) = F(n-1) + F(n-2). The smallest example of dynamic
programming: the naive recursion recomputes the same sub-problems exponentially
often, and remembering them makes it linear.

```python
fibonacci_memo(n: int) -> int       # top-down, memoised
fibonacci_bottom_up(n: int) -> int  # bottom-up, two variables
fibonacci(n: int) -> int            # = fibonacci_bottom_up
```

All raise `ValueError` for negative `n`.

## How it works
**Top-down (memoisation)**
1. Write the natural recursion `fib(k) = fib(k-1) + fib(k-2)` with base cases `k < 2`.
2. Wrap it in `functools.cache`, so each `fib(k)` is computed once and then looked up.
3. A fresh cache per call keeps the function pure and memory bounded.

**Bottom-up (tabulation)**
1. Start from `previous, current = F(0), F(1)`.
2. Repeat `n` times: `previous, current = current, previous + current`.
3. `previous` is now F(n). Only the last two values are kept.

## Complexity
| Function | Time | Space |
|---|---|---|
| naive recursion (for comparison) | O(φⁿ) ≈ O(1.6ⁿ) | O(n) stack |
| `fibonacci_memo` | O(n) | O(n) cache + O(n) stack |
| `fibonacci_bottom_up` / `fibonacci` | O(n) | O(1) |

Python ints are arbitrary precision: `fibonacci(70) == 190392490709135` is exact.

## When to use it
* As the first DP example: spot the overlapping sub-problems, then cache or tabulate.
* Top-down when only some sub-problems are needed or the recursion is the clearest
  statement; bottom-up when all are needed or depth would exceed Python's recursion limit.

## Usage
```python
from algorithms.dynamicprogramming.fibonacci import fibonacci, fibonacci_memo

assert fibonacci(50) == 12586269025
assert fibonacci_memo(10) == 55
```

## Common mistakes
* The naive recursion: `fib(40)` already makes over 300 million calls.
* A module-level cache that grows forever, or a mutable default argument used as a cache.
* Deep top-down recursion in Python: `fibonacci_memo(5000)` hits the recursion limit; use bottom-up.
* In fixed-width languages, F(93) overflows a signed 64-bit integer.

## How to run
Run the demo in `main()` at the end of `fibonacci.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.fibonacci.fibonacci
```
