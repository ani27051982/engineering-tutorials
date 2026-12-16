//! # dsa: data structures and algorithms in Rust
//!
//! Teaching implementations of the classic data structures and algorithms
//! used by every language in this repository. Each topic is one module that
//! lives in its own folder next to a `README.md` that explains the lesson:
//!
//! | Module | Folder |
//! |---|---|
//! | [`datastructures::array`] | `datastructures/array/` |
//! | [`datastructures::linkedlist`] | `datastructures/linkedlist/` |
//! | [`datastructures::stack`] | `datastructures/stack/` |
//! | [`datastructures::queue`] | `datastructures/queue/` |
//! | [`datastructures::binarysearchtree`] | `datastructures/binarysearchtree/` |
//! | [`algorithms::sorting`] | `algorithms/sorting/` |
//! | [`algorithms::searching`] | `algorithms/searching/` |
//! | [`algorithms::graph`] | `algorithms/graph/` |
//! | [`algorithms::dynamicprogramming`] | `algorithms/dynamicprogramming/` |
//! | [`algorithms::twopointers`] | `algorithms/twopointers/` |
//!
//! ## Conventions used throughout the crate
//!
//! * Operations that can fail return [`Result`] with the shared
//!   [`DsaError`] type, so callers can use `?` across topics.
//! * "Not found" is [`Option::None`], never a magic `-1`. The shared JSON
//!   fixtures write "not found" as `-1`; the regression suite maps `None`
//!   to `-1` when it compares.
//! * Library code does not panic. The few places that could (internal
//!   invariants that a bug would break) say so in their docs.

#![warn(missing_docs)]

pub mod algorithms;
pub mod datastructures;
pub mod error;

pub use error::DsaError;
