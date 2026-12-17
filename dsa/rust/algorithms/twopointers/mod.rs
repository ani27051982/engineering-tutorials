//! # Two pointers
//!
//! Keep two indices into a sequence and move them toward each other (or in
//! the same direction) based on what you see. Each step discards at least
//! one candidate for good, so problems that look O(n²) (try every pair)
//! become O(n). The trick needs some structure, usually sorted input or a
//! symmetry such as a palindrome.
//!
//! | Module | Function | Time | Extra space |
//! |---|---|---|---|
//! | [`pairsum`] | `pair_sum` | O(n) | O(1) |
//! | [`removeduplicates`] | `remove_duplicates` | O(n) | O(n) for the new `Vec` |
//! | [`validpalindrome`] | `is_palindrome` | O(n) | O(n) for the filtered bytes |
//! | [`containerwithmostwater`] | `max_area` | O(n) | O(1) |
//! | [`threesum`] | `three_sum` | O(n²) | O(n) for the sorted copy |
//!
//! Author: Animesh Kumar Dubey

pub mod containerwithmostwater;
pub mod pairsum;
pub mod removeduplicates;
pub mod threesum;
pub mod validpalindrome;
