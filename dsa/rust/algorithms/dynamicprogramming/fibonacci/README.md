# Fibonacci, top-down and bottom-up (Rust)

`fibonacci_memo`, `fibonacci_bottom_up`, `fibonacci` and `MAX_FIBONACCI_N` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_fibonacci`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_fibonacci    # or: make run EXAMPLE=dynamicprogramming_fibonacci
```

## What it is

`fib(0) = 0`, `fib(1) = 1`, `fib(n) = fib(n − 1) + fib(n − 2)`. The direct recursion recomputes
the same values exponentially often (`fib(n − 2)` is computed by both branches, and so on down),
taking O(φⁿ) time. Storing each value once is dynamic programming in its smallest form.

## How it works

**Top-down (memoisation)**, `fibonacci_memo`:

1. Keep a memo table `memo[0..=n]`, all empty.
2. `fib(k)`: if `k < 2` return `k`; if `memo[k]` is filled return it; otherwise compute
   `fib(k − 1) + fib(k − 2)`, store it in `memo[k]`, return it.

**Bottom-up (tabulation)**, `fibonacci_bottom_up` (and `fibonacci`):

1. Each value needs only the previous two, so the table collapses to two variables
   `previous = fib(i − 1)`, `current = fib(i)`.
2. Repeat `n − 1` times: `(previous, current) = (current, previous + current)` with
   `checked_add`, so an overflow becomes `None` instead of a wrong number.

Both return `None` for `n > 93`: `fib(94)` does not fit in a `u64`.

## Complexity

| Function | Time | Space |
|---|---|---|
| `fibonacci_memo` | O(n) | O(n) memo + O(n) recursion |
| `fibonacci_bottom_up` | O(n) | O(1) |

## When to use it

As the template for every DP: write the recursion, add a memo (top-down), then turn it into a loop
over subproblems in dependency order (bottom-up) and keep only what the next step needs.

## Usage

```rust
use dsa::algorithms::dynamicprogramming::fibonacci::{fibonacci, fibonacci_memo};

assert_eq!(fibonacci(70), Some(190_392_490_709_135)); // exact, no floating point
assert_eq!(fibonacci_memo(10), Some(55));
assert_eq!(fibonacci(94), None);                      // would overflow u64
```

## Common mistakes

* Floating point (Binet's formula or `f64` sums): exact only up to 2⁵³, so `fib(79)` and beyond
  come out wrong.
* Computing one step past the answer in the loop: overflows at n = 93 (guarded by
  `fibonacci_70_is_exact_and_93_does_not_overflow`).
* Memoising with a fresh table on every recursive call, which caches nothing.
