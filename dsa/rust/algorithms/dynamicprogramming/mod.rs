//! # Dynamic programming
//!
//! Dynamic programming (DP) solves a problem by combining answers to
//! smaller, **overlapping** subproblems and storing each answer so it is
//! computed once. Two styles:
//!
//! * **Top-down (memoisation)**: write the natural recursion, cache results.
//!   See `fibonacci_memo` in [`fibonacci`].
//! * **Bottom-up (tabulation)**: fill a table from the smallest subproblem
//!   upwards; no recursion. See `fibonacci_bottom_up` and every other
//!   module here.
//!
//! | Module | Function | Time | Space |
//! |---|---|---|---|
//! | [`fibonacci`] | `fibonacci_memo` | O(n) | O(n) (memo + recursion) |
//! | [`fibonacci`] | `fibonacci_bottom_up`, `fibonacci` | O(n) | O(1) |
//! | [`coinchange`] | `coin_change` | O(amount × coins) | O(amount) |
//! | [`longestcommonsubsequence`] | `lcs` | O(len(a) × len(b)) | O(len(a) × len(b)) |
//! | [`knapsack`] | `knapsack` | O(items × capacity) | O(capacity) |
//! | [`longestincreasingsubsequence`] | `lis_length` | O(n log n) | O(n) |
//! | [`longestincreasingsubsequence`] | `lis_sequence` | O(n²) | O(n) |
//! | [`editdistance`] | `edit_distance` | O(len(a) × len(b)) | O(len(b)) |
//! | [`matrixchainmultiplication`] | `matrix_chain` | O(n³) | O(n²) |
//!
//! Author: Animesh Kumar Dubey

pub mod coinchange;
pub mod editdistance;
pub mod fibonacci;
pub mod knapsack;
pub mod longestcommonsubsequence;
pub mod longestincreasingsubsequence;
pub mod matrixchainmultiplication;
