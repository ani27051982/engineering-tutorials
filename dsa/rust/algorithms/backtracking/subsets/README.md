# Subsets by backtracking (Rust)

`subsets` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `backtracking_subsets`.

```bash
cd dsa/rust
cargo run --example backtracking_subsets    # or: make run EXAMPLE=backtracking_subsets
```

## What it is

All `2ⁿ` subsets (the power set) of a list, in **backtracking pre-order**. Elements keep their
input order inside each subset and equal values are not merged.

## How it works

```text
go(start):
    emit a copy of current
    for i in start..n:
        push items[i]; go(i + 1); pop
```

Every node of this recursion tree is a different subset, so emitting at *every* node (not just at
leaves) lists each subset exactly once: `[1, 2, 3]` gives
`[], [1], [1,2], [1,2,3], [1,3], [2], [2,3], [3]`.

## Complexity

| | |
|---|---|
| Time | O(n · 2ⁿ) (2ⁿ subsets, each copied in O(n)) |
| Extra space | O(n) besides the output; recursion depth n |

## When to use it

Exhaustive search over choices (feature subsets, small set-cover instances), generating
combinations (stop at a given size), and as the template for "combination sum" style problems
where pruning cuts the tree. For n ≤ 20 the [bitmask version](../../bitmanipulation/bitmasksubsets/README.md)
needs no recursion.

## Usage

```rust
use dsa::algorithms::backtracking::subsets::subsets;

assert_eq!(subsets(&[1, 2]), vec![vec![], vec![1], vec![1, 2], vec![2]]);
assert_eq!(subsets(&[1, 2, 3]).len(), 8);
```

## Common mistakes

* Emitting only at leaves of an include/exclude tree: same subsets, different order.
* Pushing the live `current` vector instead of a copy (every entry ends up the same).
* Starting the loop at 0 instead of `start`, which produces permutations of subsets.

## Related lessons

[bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md) (same subsets, binary order),
[permutations](../permutations/README.md).
