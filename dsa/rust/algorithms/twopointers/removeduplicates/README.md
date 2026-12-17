# Remove duplicates from a sorted array (Rust)

`remove_duplicates` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `twopointers_removeduplicates`.

```bash
cd dsa/rust
cargo run --example twopointers_removeduplicates    # or: make run EXAMPLE=twopointers_removeduplicates
```

## What it is

Given a sorted slice, produce each distinct value once, in order. Because the input is sorted,
equal values are adjacent, so one pass that compares with the last kept value is enough; no hash
set needed.

## How it works

1. The output `Vec` is the "write" side; the loop over the input is the "read" pointer.
2. For each input value, keep it only if it differs from the last value written
   (`out.last() != Some(item)`).
3. The input is borrowed, not modified; a new `Vec` is returned.

(The classic in-place version uses a write index into the same array and returns the new length.)

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(n) for the returned `Vec` |

## When to use it

De-duplicating sorted data (`Vec::dedup` does the same in place), counting distinct values,
merging sorted lists without repeats, and as a model for in-place filtering.

## Usage

```rust
use dsa::algorithms::twopointers::removeduplicates::remove_duplicates;

assert_eq!(remove_duplicates(&[0, 0, 1, 1, 1, 2, 2, 3]), vec![0, 1, 2, 3]);
assert_eq!(remove_duplicates::<i32>(&[]), vec![]);
```

## Common mistakes

* Using it on unsorted input: only *adjacent* duplicates are removed (`[1, 2, 1]` stays).
* Comparing with the previous *input* element instead of the last *kept* one in the in-place
  version (here they are equivalent, but not when filtering with other rules).
* Off-by-one with the write index in the in-place version.
