# Coin change, fewest coins (Rust)

`coin_change` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_coinchange`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_coinchange    # or: make run EXAMPLE=dynamicprogramming_coinchange
```

## What it is

Given coin denominations with an unlimited supply of each, find the fewest coins that sum to an
amount, or report that it is impossible (`None`; the fixtures write `-1`). The obvious greedy
strategy (largest coin first) fails for many coin systems: with coins `[1, 3, 4]` and amount 6,
greedy takes 4 + 1 + 1 (three coins) but 3 + 3 needs two.

## How it works

1. `best[x]` = fewest coins for amount `x`; `best[0] = Some(0)`, everything else `None`
   ("not reachable yet").
2. For `x = 1..=amount`: `best[x] = min over coins c (0 < c <= x) of best[x − c] + 1`, ignoring
   coins whose `best[x − c]` is `None`.
3. Answer: `best[amount]`.

The table is filled in increasing `x`, so every `best[x − c]` is final when it is read.

## Complexity

| | |
|---|---|
| Time | O(amount × number of coins) |
| Extra space | O(amount) |

## When to use it

Making change, minimum number of steps/items to reach a total, and as the model for "unbounded"
DPs where each choice can be reused. It is also a shortest path problem (amounts are vertices,
coins are edges); the integration suite checks the two agree.

## Usage

```rust
use dsa::algorithms::dynamicprogramming::coinchange::coin_change;

assert_eq!(coin_change(&[1, 2, 5], 11), Some(3)); // 5 + 5 + 1
assert_eq!(coin_change(&[1, 3, 4], 6), Some(2));  // 3 + 3, greedy says 3 coins
assert_eq!(coin_change(&[2], 3), None);
```

## Common mistakes

* Greedy instead of DP.
* A sentinel like `amount + 1` or `i32::MAX` for "unreachable", then `+ 1` overflows or the
  sentinel leaks into the answer; `Option` makes the state explicit.
* Allowing a zero-value coin: `best[x − 0]` refers to itself. This version ignores such coins.
* Confusing it with "number of ways to make change", which sums instead of minimising.
