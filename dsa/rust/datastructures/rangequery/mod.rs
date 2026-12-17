//! # Range queries: segment tree and Fenwick tree
//!
//! Both structures answer "what is the sum of `a[l..=r]`?" in O(log n)
//! while the array keeps changing. The two naive answers are each fast at
//! only one thing: summing on demand is O(n) per query; a prefix-sum array
//! answers in O(1) but every update rewrites O(n) prefixes. These trees
//! store partial sums over cleverly chosen blocks so that a query combines
//! O(log n) blocks and an update touches O(log n) blocks.
//!
//! * [`segmenttree`]: a binary tree over the array; each node covers a
//!   range and stores its sum (and its minimum). Works for any associative
//!   operation (sum, min, max, gcd...). Point **assignment**.
//! * [`fenwicktree`] (binary indexed tree): a flat array where entry `i`
//!   holds the sum of a block whose length is the lowest set bit of `i`.
//!   Smaller and simpler, but needs an invertible operation (sums yes,
//!   minimum no). Point **increment**, plus assignment on top.
//!
//! | | Segment tree | Fenwick tree |
//! |---|---|---|
//! | build | O(n) | O(n) |
//! | query, update | O(log n) | O(log n) |
//! | space | 4n | n + 1 |
//! | range minimum | yes | no |
//!
//! Ranges are **inclusive** `[l, r]`, 0-based; `l > r` or `r >= n` is an
//! [`InvalidRange`] error, so every range on an empty tree is too.
//!
//! Author: Animesh Kumar Dubey

pub mod fenwicktree;
pub mod segmenttree;

use crate::DsaError;
use std::fmt;

/// An inclusive range `[left, right]` that is empty, reversed or reaches
/// past the end of the array.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InvalidRange {
    /// First index asked for.
    pub left: usize,
    /// Last index asked for (inclusive).
    pub right: usize,
    /// Length of the array.
    pub len: usize,
}

impl fmt::Display for InvalidRange {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            f,
            "range [{}, {}] is not inside 0..{} or is reversed",
            self.left, self.right, self.len
        )
    }
}

impl std::error::Error for InvalidRange {}

/// `Ok(())` if `left <= right < len`.
fn check_range(left: usize, right: usize, len: usize) -> Result<(), InvalidRange> {
    if left <= right && right < len {
        Ok(())
    } else {
        Err(InvalidRange { left, right, len })
    }
}

/// `Ok(())` if `index < len`.
fn check_index(index: usize, len: usize) -> Result<(), DsaError> {
    if index < len {
        Ok(())
    } else {
        Err(DsaError::IndexOutOfBounds { index, len })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn range_checks() {
        assert!(check_range(0, 0, 1).is_ok());
        assert!(check_range(2, 1, 5).is_err());
        assert!(check_range(0, 5, 5).is_err());
        assert!(check_range(0, 0, 0).is_err());
        assert_eq!(
            check_range(3, 1, 4).unwrap_err().to_string(),
            "range [3, 1] is not inside 0..4 or is reversed"
        );
        assert!(check_index(3, 3).is_err());
    }
}
