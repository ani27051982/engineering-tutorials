# Sorting (Rust)

Every sort lives in its own folder with a `mod.rs` and a `README.md`. Each one takes `&[T]` and
returns a **new** sorted `Vec<T>`; the input is borrowed immutably, so the compiler guarantees it
is never mutated. The stable sorts also have `xxx_sort_by_key(items, key)` (order records by one
key, like `slice::sort_by_key`); the comparison-based stable ones also have
`xxx_sort_by(items, compare)`. In real code use `slice::sort` (stable) or `slice::sort_unstable`.

| Folder | Function | One-line summary | Time (best / avg / worst) | Extra space | Stable | Status |
|---|---|---|---|---|---|---|
| [`bubblesort/`](bubblesort/README.md) | `bubble_sort` | swap adjacent out-of-order pairs until a pass makes no swap | O(n) / O(n²) / O(n²) | O(1) | yes | built |
| [`selectionsort/`](selectionsort/README.md) | `selection_sort` | repeatedly move the smallest remaining element to the front | O(n²) | O(1) | no | built |
| [`insertionsort/`](insertionsort/README.md) | `insertion_sort` | grow a sorted prefix, sliding each new element left | O(n) / O(n²) / O(n²) | O(1) | yes | built |
| [`mergesort/`](mergesort/README.md) | `merge_sort` | sort both halves recursively, merge them | O(n log n) always | O(n) | yes | built |
| [`quicksort/`](quicksort/README.md) | `quick_sort` | median-of-three pivot, three-way partition, recurse on the smaller side | O(n) / O(n log n) / O(n²) unlikely | O(log n) | no | built |
| [`heapsort/`](heapsort/README.md) | `heap_sort` | build a max-heap in place, move the max to the end | O(n log n) always | O(1) | no | built |
| [`countingsort/`](countingsort/README.md) | `counting_sort` | count each key, prefix sums, place right to left | O(n + k) | O(n + k) | yes | built |
| [`radixsort/`](radixsort/README.md) | `radix_sort` | stable counting pass per decimal digit, keys shifted by the minimum | O(d · (n + 10)) | O(n) | yes | built |
| [`bucketsort/`](bucketsort/README.md) | `bucket_sort` | scatter into n range buckets, insertion-sort each, concatenate | O(n) avg on uniform data / O(n²) | O(n) | yes | built |
| [`shellsort/`](shellsort/README.md) | `shell_sort` | insertion sort over shrinking gaps n/2, n/4, …, 1 | O(n²) worst with Shell's gaps | O(1) | no | built |
| [`timsort/`](timsort/README.md) | `tim_sort` | find natural runs, extend short ones with binary insertion, merge with a run stack | O(n) / O(n log n) / O(n log n) | O(n) | yes | built |

`k = max − min + 1`; `d` = decimal digits of `max − min`. "Extra space" ignores the output copy
every function makes.

## Shared test helpers

`testsupport.rs` (compiled only for `cargo test`) has `check_sorts_i64(name, sort)`, which runs a
sort over the standard edge cases (empty, one element, sorted, reversed, duplicates, negatives,
all equal) and checks the input is untouched, plus `stability_case()` for stable sorts. A new
sort's unit tests can call them:

```rust
#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("bubble_sort", bubble_sort);
    }
}
```

The regression suite runs every sort on `sorting.json` (`algorithms_sorting_fixture.rs` and
`algorithms_sorting_core_fixture.rs`), and `tests/integration/algorithms_core_all_sorts_agree.rs`
checks that all eleven agree on seeded random inputs.

## Picking one

* Tiny or nearly sorted input: insertion sort (real sorts use it for short runs).
* Need stability or guaranteed O(n log n): merge sort or Timsort (O(n) extra memory).
* Partially ordered data: Timsort, which finds the existing runs.
* Fastest in memory, stability not needed: quick sort.
* Guaranteed O(n log n) with O(1) extra space: heap sort.
* Integers in a small range (ages, scores, bytes): counting sort; many integers with few digits:
  radix sort; evenly spread values: bucket sort.
* Fewest writes: selection sort. Small arrays, tiny code, no recursion: Shell sort.
