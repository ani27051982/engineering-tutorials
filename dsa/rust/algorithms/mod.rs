//! Algorithms: step-by-step procedures that work on plain inputs (slices,
//! strings, `n` + an edge list) or on the data structures from
//! [`crate::datastructures`].
//!
//! Every category below is declared here once, built or not, so adding a
//! lesson never touches this file: a new algorithm is a folder
//! `algorithms/<category>/<algorithm>/` declared in its category's `mod.rs`.
//! [`graphutil`] is shared support code for the graph lessons, not a lesson.
//!
//! Author: Animesh Kumar Dubey

pub mod backtracking;
pub mod bitmanipulation;
pub mod divideandconquer;
pub mod dynamicprogramming;
pub mod graphordering;
pub mod graphtraversal;
pub mod graphutil;
pub mod greedy;
pub mod math;
pub mod minimumspanningtree;
pub mod searching;
pub mod shortestpath;
pub mod slidingwindow;
pub mod sorting;
pub mod stringmatching;
pub mod twopointers;
