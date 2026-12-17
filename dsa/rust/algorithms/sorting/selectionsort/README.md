# Selection sort (Rust)

`selection_sort` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_selectionsort`.

```bash
cd dsa/rust
cargo run --example sorting_selectionsort    # or: make run EXAMPLE=sorting_selectionsort
```

## What it is

Build the sorted output from the front: find the smallest remaining element and swap it into the
next position. It always does the same number of comparisons, whatever the input looks like, but
at most n − 1 swaps.

## How it works

1. Copy the input.
2. For `start = 0, 1, …, n − 2`: scan `items[start..]` for the minimum (the first one on ties)
   and swap it with `items[start]`.
3. Invariant: `items[..start]` holds the `start` smallest elements, in order.

```
[3, 1, 2]  → min of [3,1,2] is 1 → [1, 3, 2]
           → min of [3,2]   is 2 → [1, 2, 3]
```

## Complexity

| | |
|---|---|
| Time | Θ(n²) comparisons always (n(n − 1)/2) |
| Swaps | at most n − 1 |
| Extra space | O(1) besides the output copy |
| Stable | no: the long-distance swap can jump an element over an equal one |

## When to use it

When writes are much more expensive than reads (each element moves at most once), or to teach the
"select the next output element" idea that heap sort speeds up. Not when the input may be nearly
sorted: selection sort cannot take advantage of it.

## Usage

```rust
use dsa::algorithms::sorting::selectionsort::selection_sort;

assert_eq!(selection_sort(&[3, -1, 2, -1]), vec![-1, -1, 2, 3]);
```

## Common mistakes

* Expecting stability: `[(2,a), (2,b), (1,c)]` becomes `[(1,c), (2,b), (2,a)]`
  (unit test `is_not_stable`).
* Swapping every time a smaller element is seen during the scan (that is a clumsy bubble sort);
  remember the index and swap once.
* Looping `start` to `n − 1` inclusive: the last element is already in place.

## Related lessons

[heapsort](../heapsort/README.md) (selection with a heap: O(n log n)),
[bubblesort](../bubblesort/README.md), [insertionsort](../insertionsort/README.md).
