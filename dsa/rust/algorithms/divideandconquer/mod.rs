//! # Divide and conquer
//!
//! Split the problem into independent smaller parts, solve them
//! recursively, and combine the answers. The running time follows from the
//! recurrence `T(n) = a·T(n/b) + f(n)` (the master theorem): merge sort is
//! `2T(n/2) + O(n) = O(n log n)`, Strassen is `7T(n/2) + O(n²) = O(n^2.81)`.
//! Quickselect is the odd one out: it recurses into only one part.
//!
//! | Module | Function | Time |
//! |---|---|---|
//! | [`mergesort`] | `merge_sort_count_inversions` | O(n log n) |
//! | [`quickselect`] | `quickselect` | O(n) average, O(n²) worst |
//! | [`closestpair`] | `closest_pair` | O(n log n) |
//! | [`strassen`] | `strassen`, `naive_multiply` | O(n^2.81), O(n³) |
//!
//! Author: Animesh Kumar Dubey

pub mod closestpair;
pub mod mergesort;
pub mod quickselect;
pub mod strassen;
