# Shell sort (Rust)

`shell_sort` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_shellsort`.

```bash
cd dsa/rust
cargo run --example sorting_shellsort    # or: make run EXAMPLE=sorting_shellsort
```

## What it is

Insertion sort's weakness is that elements move one position at a time. Shell sort first runs
insertion sort on elements far apart (a large *gap*), so out-of-place elements jump long
distances early, then shrinks the gap down to 1. The final gap-1 pass is a plain insertion sort on
data that is already nearly sorted.

## How it works

1. Gaps: Shell's original sequence `n/2, n/4, …, 1`.
2. For each gap, a **gapped insertion sort**: for `i = gap..n`, slide `items[i]` left in steps of
   `gap` while the element `gap` positions before it is larger.
3. After a pass the slice is "gap-sorted" (every subsequence of elements `gap` apart is sorted),
   and later passes never undo that. The gap-1 pass guarantees a sorted result.

```
[9, 8, 7, 1, 2, 3], gap 3: pairs (9,1) (8,2) (7,3) → [1, 2, 3, 9, 8, 7]
gap 1: insertion sort on nearly sorted data → [1, 2, 3, 7, 8, 9]
```

## Complexity

| | |
|---|---|
| Time | O(n²) worst with Shell's gaps; better sequences (Knuth's `(3^k − 1)/2`, Ciura's) reach about O(n^1.3) in practice |
| Extra space | O(1) besides the output copy |
| Stable | no: long jumps carry elements past equal ones |

## When to use it

Small to medium arrays where code size and memory matter (embedded systems, the occasional libc
`qsort` fallback). It is in-place, non-recursive and much faster than insertion sort on random
data. When stability or guaranteed O(n log n) matters, use merge sort or heap sort.

## Usage

```rust
use dsa::algorithms::sorting::shellsort::shell_sort;

assert_eq!(shell_sort(&[9, 8, 7, 1, 2, 3]), vec![1, 2, 3, 7, 8, 9]);
```

## Common mistakes

* Forgetting the final gap of 1: the result is only gap-sorted.
* Comparing `items[j]` with `items[j − 1]` inside a gapped pass instead of `items[j − gap]`.
* Expecting stability.

## Related lessons

[insertionsort](../insertionsort/README.md) (the gap-1 pass), [timsort](../timsort/README.md),
[heapsort](../heapsort/README.md) (in-place with a guaranteed bound).
