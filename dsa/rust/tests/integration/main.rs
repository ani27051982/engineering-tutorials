//! Integration suite: several topics used together.
//!
//! Unit tests (inside each module) check one topic at a time. These tests
//! check that topics agree with each other, which catches bugs a unit test
//! with hand-picked inputs can miss: a sort that is "almost" right breaks
//! binary search, a BST that drops a value disagrees with merge sort, and
//! so on. Random inputs come from a seeded generator, so every run (and
//! every failure) is reproducible.
//!
//! Run with `make test-integration` or `cargo test --test integration`.

mod support;

mod bst_matches_sorting;
mod dedup_matches_bst;
mod dp_cross_checks;
mod graph_traversals_agree;
mod sorting_then_searching;
mod stack_queue_list_array;
