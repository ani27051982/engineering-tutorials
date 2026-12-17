//! # Searching
//!
//! One module per algorithm. "Not found" is `None` (the fixtures write it
//! as `-1`), and every search over sorted input returns the **leftmost**
//! match when the target occurs more than once.
//!
//! | Module | Functions | Needs sorted input | Time |
//! |---|---|---|---|
//! | [`linearsearch`] | `linear_search` | no | O(n) |
//! | [`binarysearch`] | `binary_search` (leftmost), `lower_bound`, `search_rotated` | yes (rotated sorted for `search_rotated`) | O(log n) |
//! | [`jumpsearch`] | `jump_search` | yes | O(√n) |
//! | [`interpolationsearch`] | `interpolation_search` | yes (integers) | O(log log n) uniform, O(n) worst |
//! | [`exponentialsearch`] | `exponential_search` | yes | O(log i), i = answer position |
//! | [`ternarysearch`] | `ternary_search` | strictly unimodal | O(log n) |
//! | [`binarysearchonanswer`] | `integer_sqrt`, `ship_within_days`, `min_eating_speed` | n/a (searches the answer) | O(log range) checks |
//!
//! Binary search is easy to get subtly wrong. The versions here use one
//! half-open interval `[lo, hi)` wherever they can, which removes most
//! off-by-one traps: the loop runs while the interval is non-empty, and
//! every branch strictly shrinks it. (Interpolation and ternary search
//! follow their textbook closed-interval forms and say so.)
//!
//! Author: Animesh Kumar Dubey

pub mod binarysearch;
pub mod binarysearchonanswer;
pub mod exponentialsearch;
pub mod interpolationsearch;
pub mod jumpsearch;
pub mod linearsearch;
pub mod ternarysearch;
