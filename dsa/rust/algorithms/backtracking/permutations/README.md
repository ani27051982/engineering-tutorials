# Permutations (Rust)

`permutations` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `backtracking_permutations`.

```bash
cd dsa/rust
cargo run --example backtracking_permutations    # or: make run EXAMPLE=backtracking_permutations
```

## What it is

All `n!` orderings of a list. The contract fixes the **order** of the output: positions are chosen
in increasing index order at every depth, so the result is the lexicographic order of the *index*
sequences, starting with the input itself. Equal values are not merged.

## How it works

1. Keep `current` (the arrangement being built) and `used[i]` (is position `i` already placed?).
2. If `current` has `n` elements, emit a copy.
3. Otherwise, for each unused position `i` in increasing order: mark it, push `items[i]`, recurse,
   then pop and unmark (*choose, explore, unchoose*).

`[3, 1, 2]` starts `[3,1,2], [3,2,1], [1,3,2], …`; `[1, 1, 2]` gives six lists (two pairs equal);
`[]` gives `[[]]`.

## Complexity

| | |
|---|---|
| Time | O(n · n!) (n! leaves, each copied in O(n)) |
| Extra space | O(n) besides the output; recursion depth n |

## When to use it

Brute-force search over orderings (small travelling-salesman instances, scheduling, puzzles), test
generation. For only the *next* permutation, the in-place "next_permutation" algorithm is O(n) per
step. To skip duplicate arrangements, sort first and skip a value equal to its unused left
neighbour.

## Usage

```rust
use dsa::algorithms::backtracking::permutations::permutations;

assert_eq!(permutations(&[1, 2, 3]).len(), 6);
assert_eq!(permutations(&[3, 1, 2])[1], vec![3, 2, 1]);
assert_eq!(permutations::<i64>(&[]), vec![Vec::<i64>::new()]);
```

## Common mistakes

* Swap-based generation: all permutations, but in a different order.
* Sorting the input first (changes the order of the output).
* Pushing the live `current` instead of a copy.
* Treating `[]` as having no permutations: it has exactly one.

## Related lessons

[subsets](../subsets/README.md), [nqueens](../nqueens/README.md).
