//! # Searching
//!
//! One module per algorithm.
//!
//! | Module | Functions | Needs sorted input | Time |
//! |---|---|---|---|
//! | [`linearsearch`] | `linear_search` | no | O(n) |
//! | [`binarysearch`] | `binary_search` (leftmost), `lower_bound`, `search_rotated` | yes (rotated sorted for `search_rotated`) | O(log n) |
//! | [`binarysearchonanswer`] | `integer_sqrt` | n/a (searches the answer) | O(log n) |
//!
//! Binary search is easy to get subtly wrong. The versions here use one
//! half-open interval `[lo, hi)` everywhere, which removes most off-by-one
//! traps: the loop runs while the interval is non-empty, and every branch
//! strictly shrinks it.

pub mod binarysearch;
pub mod binarysearchonanswer;
pub mod linearsearch;
