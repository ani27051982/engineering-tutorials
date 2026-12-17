# Fibonacci, top-down and bottom-up (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/fibonacci`, file `fibonacci.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/fibonacci/demo
```

## What it is

F(0) = 0, F(1) = 1, F(n) = F(n-1) + F(n-2). The naive recursion recomputes
the same values an exponential number of times (F(2) alone is computed
F(n-1) times), which makes Fibonacci the classic first example of dynamic
programming (DP). Both DP styles are shown:

* **Top-down / memoisation** (`FibonacciMemo`): the natural recursion plus a
  cache.
* **Bottom-up / tabulation** (`FibonacciBottomUp`): fill the table from the
  base cases upwards; here the table shrinks to two variables.

## How it works

Top-down:
1. Validate `n` (`0 <= n <= MaxFibonacci`).
2. `fib(k)`: return `k` for `k < 2`; return the cached value if any;
   otherwise compute `fib(k-1) + fib(k-2)`, cache it and return it.

Bottom-up:
1. Validate `n`.
2. `prev, cur = F(0), F(1)`; repeat `n` times: `prev, cur = cur, prev+cur`.
3. Return `prev` (= F(n)).

## Complexity

| Function | Time | Space |
|---|---|---|
| `FibonacciMemo` | O(n) | O(n) cache + O(n) recursion |
| `FibonacciBottomUp` | O(n) | O(1) |
| naive recursion (not provided) | O(phi^n), phi ~ 1.618 | O(n) |

## When to use it

* Top-down when only some subproblems are needed or the recursion is the
  clearest way to state the problem.
* Bottom-up when every subproblem is needed anyway: no recursion depth
  limit, and the table can often shrink.

## API

```go
const MaxFibonacci = 92 // F(93) overflows int64
var ErrNegativeInput, ErrOverflow error
func FibonacciMemo(n int) (int64, error)
func FibonacciBottomUp(n int) (int64, error)
```

## Usage

```go
f, _ := fibonacci.FibonacciBottomUp(70) // 190392490709135
```

## Common mistakes

* **Overflow**: F(93) does not fit in int64; this package returns
  `ErrOverflow` instead of a wrapped-around number. Languages that use
  doubles are exact only up to 2^53 (F(78)).
* **A memo shared between calls** without thinking about concurrency; here
  each call gets its own map.
* **Off-by-one base cases** (starting from F(1) = F(2) = 1 and shifting
  every index).
