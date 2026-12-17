# Jump search (Rust)

`jump_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_jumpsearch`.

```bash
cd dsa/rust
cargo run --example searching_jumpsearch    # or: make run EXAMPLE=searching_jumpsearch
```

## What it is

A search over a sorted list that jumps ahead in fixed blocks of `√n` elements until it overshoots
the target, then scans one block linearly. Fewer comparisons than a linear scan, and, unlike
binary search, it only ever moves forward, plus one backward step to the block start. That
matters on media where going back is expensive (tapes, linked blocks).

## How it works

1. `step = ⌊√n⌋`, computed with the [integer square root](../binarysearchonanswer/README.md)
   lesson (no floating point), at least 1.
2. `prev = 0`, `end = step`. While `end < n` and the block's **last** element
   `items[end − 1] < target`: the target cannot be in this block, so `prev = end`,
   `end += step`.
3. Scan `items[prev .. min(end, n)]` left to right: the first element equal to the target is the
   answer (leftmost, since no earlier block holds it); the first element greater than the target
   means it is absent.

```
items = [0, 1, 2, 3, 3, 3, 3, 3, 3, 4, …], n = 16, step = 4, target 3
block [0..4): last item 3 is not < 3 → stop jumping, scan → index 3
```

## Complexity

| | |
|---|---|
| Time | O(√n): at most n/step jumps plus one block of `step` |
| Extra space | O(1) |

## When to use it

Sorted data where stepping backwards is costly, or as a stepping stone to understanding block
decomposition. On an in-memory array, binary search (O(log n)) is faster.

## Usage

```rust
use dsa::algorithms::searching::jumpsearch::jump_search;

let items = [0, 1, 2, 3, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10];
assert_eq!(jump_search(&items, &3), Some(3)); // leftmost copy
assert_eq!(jump_search(&items, &11), None);
```

## Common mistakes

* Testing the block's *first* element instead of its last: a run of duplicates that straddles a
  block boundary is entered in the middle and a later copy is returned (named bug
  `jump_search_returns_leftmost_duplicate`).
* `step = 0` for tiny inputs (the loop never advances); clamp to at least 1.
* Floating-point `sqrt` with rounding surprises; the integer square root avoids them.
* Scanning past `n` in the last, partial block.

## Related lessons

[linearsearch](../linearsearch/README.md), [binarysearch](../binarysearch/README.md),
[exponentialsearch](../exponentialsearch/README.md),
[binarysearchonanswer](../binarysearchonanswer/README.md) (`integer_sqrt`).
