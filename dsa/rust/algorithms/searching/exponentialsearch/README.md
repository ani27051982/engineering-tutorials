# Exponential search (Rust)

`exponential_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_exponentialsearch`.

```bash
cd dsa/rust
cargo run --example searching_exponentialsearch    # or: make run EXAMPLE=searching_exponentialsearch
```

## What it is

Find a range that contains the target by doubling a bound (1, 2, 4, 8, …), then binary search
inside it. The cost depends on the **position** of the answer, not on the length of the list, so
it is ideal when the target is likely near the front, or when the list is unbounded (a stream or
an infinite function) and its length is unknown.

## How it works

1. Empty list: not found.
2. `bound = 1`; while `bound < n` and `items[bound] < target`: `bound *= 2`.
3. Every element before `bound / 2` is smaller than the target, and `items[bound]` (if it exists)
   is not, so the leftmost copy of the target is in `[bound / 2, min(bound, n − 1)]`.
4. Run the [`lower_bound`](../binarysearch/README.md) lesson on that window (half-open,
   `[bound / 2, min(bound, n − 1) + 1)`) and check whether it found the target.

```
items = [0, 1, …, 16] (17 values), target 16
bound: 1 → 2 → 4 → 8 → 16 (items[16] = 16 is not < 16)
window [8, 16] → lower_bound → index 16
```

## Complexity

| | |
|---|---|
| Time | O(log i), i = position of the answer (doubling, then a binary search over ≤ i elements) |
| Extra space | O(1) |

## When to use it

Sorted data where the answer tends to be near the start, unbounded or lazily produced sequences,
and "galloping" inside merge algorithms (Timsort's galloping mode is exponential search).

## Usage

```rust
use dsa::algorithms::searching::exponentialsearch::exponential_search;

let items: Vec<i32> = (0..17).collect();
assert_eq!(exponential_search(&items, &0), Some(0));
assert_eq!(exponential_search(&items, &16), Some(16));
assert_eq!(exponential_search(&items, &17), None);
```

## Common mistakes

* Starting the window at `bound` instead of `bound / 2`, or the bound at 0 (it never doubles):
  index 0 or the first block is skipped (named bug
  `exponential_search_covers_index_zero_and_the_last_index`).
* Not clamping the window to `n − 1`: the last elements are skipped or indexed out of range.
* Using a plain "any match" binary search for the second phase: duplicates then return a
  non-leftmost index.

## Related lessons

[binarysearch](../binarysearch/README.md) (`lower_bound`), [jumpsearch](../jumpsearch/README.md),
[timsort](../../sorting/timsort/README.md).
