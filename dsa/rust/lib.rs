//! # dsa: data structures and algorithms in Rust
//!
//! Teaching implementations of the classic data structures and algorithms
//! used by every language in this repository. Each lesson is one module that
//! lives in its own folder next to a `README.md` that explains it:
//!
//! * `datastructures/<topic>/`: one folder per data structure
//!   ([`datastructures`] lists all fifteen, built and coming).
//! * `algorithms/<category>/<algorithm>/`: one folder per algorithm, grouped
//!   in fifteen categories ([`algorithms`]). For example
//!   [`algorithms::sorting::mergesort`] lives in `algorithms/sorting/mergesort/`
//!   and [`algorithms::graphtraversal::bfs`] in `algorithms/graphtraversal/bfs/`.
//! * `algorithms/graphutil/`: shared support code (edge lists to adjacency
//!   lists) for the graph lessons.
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
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod algorithms;
pub mod datastructures;
pub mod error;

pub use error::DsaError;
