//! # String matching
//!
//! Find every occurrence of a pattern in a text (or, for Manacher, the
//! longest palindrome) faster than re-checking every position from scratch.
//!
//! The four search lessons share one contract:
//! `<name>_search(text, pattern) -> Result<Vec<usize>, EmptyPattern>` returns
//! every start index (0-based, ascending) where `pattern` occurs,
//! **overlapping matches included** (`"aa"` in `"aaaa"` is at 0, 1 and 2); a
//! pattern longer than the text gives `[]`; an empty pattern is an
//! [`EmptyPattern`] error (it would "occur" at every position, which is never
//! what a caller means). All of them work on bytes: the strings in this
//! course are ASCII.
//!
//! | Module | Functions | Time |
//! |---|---|---|
//! | [`naive`] | `naive_search` | O(n·m) |
//! | [`kmp`] | `prefix_function`, `kmp_search` | O(n + m) |
//! | [`rabinkarp`] | `rabin_karp_hash`, `rabin_karp_search` | O(n + m) expected, O(n·m) worst |
//! | [`zalgorithm`] | `z_array`, `z_search` | O(n + m) |
//! | [`manacher`] | `manacher` | O(n) |
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

pub mod kmp;
pub mod manacher;
pub mod naive;
pub mod rabinkarp;
pub mod zalgorithm;

/// The error of every search function in this category: the pattern is
/// empty.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct EmptyPattern;

impl fmt::Display for EmptyPattern {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "the pattern is empty")
    }
}

impl std::error::Error for EmptyPattern {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_pattern_message() {
        assert_eq!(EmptyPattern.to_string(), "the pattern is empty");
    }
}
