# Dynamic programming (Rust)

Fibonacci (two styles), coin change, longest common subsequence and 0/1 knapsack in
[`mod.rs`](mod.rs).

## Concept

Dynamic programming (DP) applies when a problem splits into **overlapping subproblems** with
**optimal substructure**: the best answer is built from best answers to smaller versions. Store
each subproblem's answer so it is computed once.

* **Top-down (memoisation)**: write the natural recursion and cache results.
  `fibonacci_memo` turns the O(φⁿ) recursion into O(n).
* **Bottom-up (tabulation)**: fill a table from the smallest case upward, no recursion.
  `fibonacci_bottom_up` notices it only ever needs the last two values: O(1) space.

| Function | Table entry means | Recurrence |
|---|---|---|
| `coin_change` | `best[x]` = fewest coins for amount `x` | `min(best[x − c] + 1)` over coins |
| `lcs` | `t[i][j]` = LCS of `a[..i]`, `b[..j]` | match: `t[i−1][j−1] + 1`, else `max(t[i−1][j], t[i][j−1])` |
| `knapsack` | `best[c]` = best value within capacity `c` | `max(best[c], best[c − w] + v)`, `c` descending |

## When to use it

When brute force re-solves the same subproblems: counting paths, edit distance, scheduling,
resource allocation, sequence alignment. If a greedy choice is provably optimal, greedy is
simpler; coin change with coins `[1, 3, 4]` and amount 6 shows greedy failing (4+1+1 vs 3+3).

## Complexity

| Function | Time | Space |
|---|---|---|
| `fibonacci_memo` | O(n) | O(n) |
| `fibonacci_bottom_up` | O(n) | O(1) |
| `coin_change` | O(amount × coins) | O(amount) |
| `lcs` | O(len a × len b) | O(len a × len b) |
| `knapsack` | O(items × capacity) | O(capacity) |

## API

```rust
pub const MAX_FIBONACCI_N: u32 = 93;
pub fn fibonacci_memo(n: u32) -> Option<u64>;       // None if fib(n) > u64::MAX
pub fn fibonacci_bottom_up(n: u32) -> Option<u64>;
pub fn fibonacci(n: u32) -> Option<u64>;            // = bottom-up
pub fn coin_change(coins: &[usize], amount: usize) -> Option<usize>; // None = impossible (-1 in fixtures)
pub fn lcs(a: &str, b: &str) -> usize;              // compares chars
pub fn knapsack(weights: &[usize], values: &[u64], capacity: usize) -> Result<u64, DsaError>;
```

## Usage

```rust
use dsa::algorithms::dynamicprogramming::*;

assert_eq!(fibonacci(70), Some(190_392_490_709_135));   // exact, no floating point
assert_eq!(coin_change(&[1, 3, 4], 6), Some(2));
assert_eq!(lcs("abcde", "ace"), 3);
assert_eq!(knapsack(&[1, 3, 4, 5], &[1, 4, 5, 7], 7)?, 9);
```

## Common mistakes

* Floating point for Fibonacci: f64 is exact only up to 2⁵³.
* Computing one step past the answer in the bottom-up loop: it overflows `u64` at n = 93
  (guarded by `fibonacci_70_is_exact_and_93_does_not_overflow`).
* Looping knapsack capacities **upwards**, which reuses an item (unbounded knapsack;
  guarded by `knapsack_counts_each_item_once`).
* Using a sentinel like `amount + 1` for "unreachable" and forgetting to translate it back;
  `Option` makes the "unreachable" state explicit.
* LCS (subsequence) vs longest common substring (contiguous): different recurrences.
