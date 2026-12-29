# Insertion sort (Rust)

`insertion_sort`, `insertion_sort_by` (custom comparison) and `insertion_sort_by_key` (order
records by one key, stable) in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_insertionsort`.

```bash
cd dsa/rust
cargo run --example sorting_insertionsort    # or: make run EXAMPLE=sorting_insertionsort
```

## What it is

The way most people sort a hand of cards: take the next card and slide it left until it sits
after a smaller one. The part already handled is always sorted.

## How it works

1. Treat `items[..1]` as a sorted prefix (one element is always sorted).
2. For `i = 1, 2, …`: the new element is `items[i]`.
3. While it is **strictly** smaller than its left neighbour, swap them and step left.
4. Now `items[..=i]` is sorted; continue with the next `i`.

Stopping on "not strictly smaller" leaves equal elements in their original order: the sort is
**stable**.

## Complexity

| Case | Time | Why |
|---|---|---|
| Best (already sorted) | O(n) | each new element stops immediately |
| Average / worst (reversed) | O(n²) | element `i` may slide `i` places |
| Extra space | O(1) | swaps in place (the function sorts a copy it returns) |

## When to use it

Small inputs (tens of elements) and nearly sorted data, where it beats O(n log n) sorts because
it has almost no overhead. Timsort and introsort use it for short runs.

## Usage

```rust
use dsa::algorithms::sorting::insertionsort::insertion_sort;

let sorted = insertion_sort(&[5, 2, 4, 6, 1, 3]);
assert_eq!(sorted, vec![1, 2, 3, 4, 5, 6]);
assert_eq!(insertion_sort(&["pear", "fig"]), vec!["fig", "pear"]);

// Stable by key: records with equal keys keep their input order.
use dsa::algorithms::sorting::insertionsort::insertion_sort_by_key;
let records = [(2, "b"), (1, "z"), (2, "a")];
assert_eq!(insertion_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
```

## Common mistakes

* Comparing with `<=` instead of `<`: equal elements get swapped and stability is lost.
* Starting the outer loop at 0, or letting `j` go below 0 (`usize` underflow in Rust).
* Using it on large random inputs: quadratic time adds up fast (10⁵ random elements ≈ 2.5·10⁹ steps).

## Related lessons

[bubblesort](../bubblesort/README.md), [shellsort](../shellsort/README.md) (insertion over
shrinking gaps), [bucketsort](../bucketsort/README.md) and [timsort](../timsort/README.md) (both
use it on small pieces).
