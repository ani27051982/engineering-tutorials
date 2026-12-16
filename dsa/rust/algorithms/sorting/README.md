# Sorting (Rust)

Every sort lives in its own folder with a `mod.rs` and a `README.md`. Each one takes `&[T]` and
returns a **new** sorted `Vec<T>`; the input is borrowed immutably, so the compiler guarantees it
is never mutated. In real code use `slice::sort` (stable) or `slice::sort_unstable`.

| Folder | Function | One-line summary | Time (best / avg / worst) | Extra space | Stable | Status |
|---|---|---|---|---|---|---|
| `bubblesort/` | | swap adjacent out-of-order pairs until a pass makes no swap | O(n) / O(n²) / O(n²) | O(1) | yes | coming |
| `selectionsort/` | | repeatedly move the smallest remaining element to the front | O(n²) | O(1) | no | coming |
| [`insertionsort/`](insertionsort/README.md) | `insertion_sort` | grow a sorted prefix, sliding each new element left | O(n) / O(n²) / O(n²) | O(1) | yes | built |
| [`mergesort/`](mergesort/README.md) | `merge_sort` | sort both halves recursively, merge them | O(n log n) always | O(n) | yes | built |
| [`quicksort/`](quicksort/README.md) | `quick_sort` | median-of-three pivot, three-way partition, recurse on the smaller side | O(n) / O(n log n) / O(n²) unlikely | O(log n) | no | built |
| [`heapsort/`](heapsort/README.md) | `heap_sort` | build a max-heap in place, move the max to the end | O(n log n) always | O(1) | no | built |
| [`countingsort/`](countingsort/README.md) | `counting_sort` | count each integer value, write them out in order | O(n + k) | O(k) | yes | built |
| `radixsort/` | | stable counting sort digit by digit | O(d · (n + b)) | O(n + b) | yes | coming |
| `bucketsort/` | | scatter into range buckets, sort each, concatenate | O(n + k) avg / O(n²) | O(n + k) | yes | coming |
| `shellsort/` | | insertion sort over shrinking gaps | depends on gaps, ~O(n^1.3) | O(1) | no | coming |
| `timsort/` | | find natural runs, extend short ones with insertion sort, merge | O(n) / O(n log n) / O(n log n) | O(n) | yes | coming |

`k = max − min + 1`; `d` digits in base `b`. "Extra space" ignores the output copy every
function makes.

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

## Picking one

* Tiny or nearly sorted input: insertion sort (real sorts use it for short runs).
* Need stability or guaranteed O(n log n): merge sort (O(n) extra memory).
* Fastest in memory, stability not needed: quick sort.
* Guaranteed O(n log n) with O(1) extra space: heap sort.
* Integers in a small range (ages, scores, bytes): counting sort.
