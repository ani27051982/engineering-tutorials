//! # Sorting
//!
//! One module per algorithm. Every sort takes a borrowed slice and returns a
//! **new** sorted `Vec`, so the input is never mutated (the borrow checker
//! enforces that promise). The stable sorts also come as `xxx_sort_by_key`
//! (order records by one key, like `slice::sort_by_key`), and the
//! comparison-based stable sorts as `xxx_sort_by` (custom comparison).
//!
//! | Module | Function | Best | Average | Worst | Extra space | Stable |
//! |---|---|---|---|---|---|---|
//! | [`bubblesort`] | `bubble_sort` | O(n) | O(n²) | O(n²) | O(1) | yes |
//! | [`selectionsort`] | `selection_sort` | O(n²) | O(n²) | O(n²) | O(1) | no |
//! | [`insertionsort`] | `insertion_sort` | O(n) | O(n²) | O(n²) | O(1) | yes |
//! | [`mergesort`] | `merge_sort` | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
//! | [`quicksort`] | `quick_sort` | O(n) | O(n log n) | O(n²) (very unlikely) | O(log n) stack | no |
//! | [`heapsort`] | `heap_sort` | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
//! | [`countingsort`] | `counting_sort` | O(n + k) | O(n + k) | O(n + k) | O(n + k) | yes |
//! | [`radixsort`] | `radix_sort` | O(d·(n + 10)) | O(d·(n + 10)) | O(d·(n + 10)) | O(n) | yes |
//! | [`bucketsort`] | `bucket_sort` | O(n) | O(n) uniform data | O(n²) | O(n) | yes |
//! | [`shellsort`] | `shell_sort` | O(n log n) | depends on gaps | O(n²) (Shell's gaps) | O(1) | no |
//! | [`timsort`] | `tim_sort` | O(n) | O(n log n) | O(n log n) | O(n) | yes |
//!
//! (`k` is the value range `max - min + 1`, `d` the number of decimal
//! digits of `max - min`; the extra-space column ignores the output copy
//! every function makes.)
//!
//! In real code use `slice::sort` (stable) or `slice::sort_unstable`.
//!
//! Author: Animesh Kumar Dubey

pub mod bubblesort;
pub mod bucketsort;
pub mod countingsort;
pub mod heapsort;
pub mod insertionsort;
pub mod mergesort;
pub mod quicksort;
pub mod radixsort;
pub mod selectionsort;
pub mod shellsort;
pub mod timsort;

#[cfg(test)]
pub(crate) mod testsupport;
