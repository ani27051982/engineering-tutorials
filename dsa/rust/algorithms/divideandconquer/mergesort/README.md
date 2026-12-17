# Merge sort, counting inversions (Rust)

`merge_sort_count_inversions` in [`mod.rs`](mod.rs), returning
`SortedWithInversions { sorted, inversions }`.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `divideandconquer_mergesort`.

```bash
cd dsa/rust
cargo run --example divideandconquer_mergesort    # or: make run EXAMPLE=divideandconquer_mergesort
```

## What it is

An **inversion** is a pair of positions `i < j` with `items[i] > items[j]`. The count measures how
far a list is from sorted: 0 for sorted input, n(n−1)/2 for reversed input. It is also the number
of swaps bubble sort or insertion sort would make, and the Kendall tau distance between two
rankings. Checking every pair is O(n²); merge sort counts them in O(n log n). The sort itself is
explained in the [sorting lesson](../../sorting/mergesort/README.md); this one is about the
divide-and-conquer framing.

## How it works

Inversions of a list = inversions inside the left half + inside the right half + pairs with one
element in each half. The first two come from recursion; the merge counts the third:

1. Split in half; sort and count each half recursively.
2. Merge the sorted halves. On `left[i] <= right[j]` take from the **left** (equal values are not
   inversions).
3. When `right[j]` is taken instead, every remaining `left[i..]` is greater than it and came
   before it in the input: add `left.len() − i` inversions at once.

## Complexity

| | |
|---|---|
| Time | O(n log n) (`T(n) = 2T(n/2) + O(n)`) |
| Extra space | O(n) for the merge buffer; recursion depth ⌈log₂ n⌉ |

## When to use it

Measuring how similar two rankings are (recommendation systems, voting), counting "out of order"
pairs in data, and as the standard example of doing extra work inside a divide-and-conquer combine
step. A Fenwick tree over ranks also counts inversions in O(n log n).

## Usage

```rust
use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;

let result = merge_sort_count_inversions(&[2, 4, 1, 3, 5]);
assert_eq!(result.sorted, vec![1, 2, 3, 4, 5]);
assert_eq!(result.inversions, 3);
assert_eq!(merge_sort_count_inversions(&[2, 2, 2, 2]).inversions, 0);
```

## Common mistakes

* `<` instead of `<=` in the merge, which counts equal pairs (`[2,2,2,2]` must give 0).
* Adding 1 instead of `len(left) − i` when taking from the right.
* Counting in a 32-bit integer: n = 10⁵ reversed already has about 5·10⁹ inversions (this uses `u64`).

## Related lessons

[mergesort (sorting)](../../sorting/mergesort/README.md), [quickselect](../quickselect/README.md),
[rangequery](../../../datastructures/rangequery/README.md) (Fenwick tree alternative).
