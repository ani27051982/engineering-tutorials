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

pub mod coinchange;
pub mod fibonacci;
pub mod knapsack;
pub mod longestcommonsubsequence;
