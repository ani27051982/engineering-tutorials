//! # Sorting
//!
//! One module per algorithm. Every sort takes a borrowed slice and returns a
//! **new** sorted `Vec`, so the input is never mutated (the borrow checker
//! enforces that promise).
//!
//! | Module | Function | Best | Average | Worst | Extra space | Stable |
//! |---|---|---|---|---|---|---|
//! | [`insertionsort`] | `insertion_sort` | O(n) | O(n²) | O(n²) | O(1) | yes |
//! | [`mergesort`] | `merge_sort` | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
//! | [`quicksort`] | `quick_sort` | O(n) | O(n log n) | O(n²) (very unlikely) | O(log n) stack | no |
//! | [`heapsort`] | `heap_sort` | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
//! | [`countingsort`] | `counting_sort` | O(n + k) | O(n + k) | O(n + k) | O(k) | yes |
//!
//! (`k` is the value range `max - min + 1`; the extra-space column ignores
//! the output copy every function makes.)
//!
//! In real code use `slice::sort` (stable) or `slice::sort_unstable`.

pub mod countingsort;
pub mod heapsort;
pub mod insertionsort;
pub mod mergesort;
pub mod quicksort;

#[cfg(test)]
pub(crate) mod testsupport;
