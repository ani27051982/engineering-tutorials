//! # Fenwick tree (binary indexed tree)
//!
//! A flat array `tree[1..=n]` (1-based: index 0 is unused) where `tree[i]`
//! holds the sum of the `lowbit(i)` elements ending at position `i`, with
//! `lowbit(i) = i & −i`, the lowest set bit of `i`. For `n = 8`:
//!
//! ```text
//! i       1    2      3    4        5    6      7    8
//! covers  a1   a1..a2 a3   a1..a4   a5   a5..a6 a7   a1..a8
//! ```
//!
//! * **Prefix sum** of the first `i` elements: add `tree[i]`, strip the
//!   lowest bit (`i -= lowbit(i)`), repeat until 0. Each step removes one
//!   set bit, so at most log2(n) steps.
//! * **Add** `delta` at position `i`: add to `tree[i]`, then move to the
//!   next block that also covers `i` (`i += lowbit(i)`), until past `n`.
//! * **Range sum** `[l, r]` = prefix(r + 1) − prefix(l): it works because
//!   sums can be subtracted, which is also why a Fenwick tree cannot answer
//!   range *minimum* queries (use the segment tree).
//!
//! The API is 0-based like the rest of the crate; the `+ 1` to the internal
//! 1-based index happens in one place. A copy of the plain values makes
//! `get` O(1) and turns assignment into `add(i, value − a[i])`.
//!
//! In Rust, `i & i.wrapping_neg()` computes `i & −i` on unsigned integers.
//!
//! | Operation | Time |
//! |---|---|
//! | build | O(n) |
//! | `prefix_sum`, `range_sum`, `add`, `update` | O(log n) |
//! | `get`, `len` | O(1) |
//!
//! Author: Animesh Kumar Dubey

use super::{check_index, check_range, InvalidRange};
use crate::DsaError;

/// The lowest set bit of `i`: `i & −i` (two's complement). `lowbit(12) == 4`.
fn lowbit(i: usize) -> usize {
    i & i.wrapping_neg()
}

/// A Fenwick tree over `i64` values with prefix sums and point updates.
///
/// Invariant: `tree[i]` (1-based) equals the sum of
/// `values[i − lowbit(i) .. i]` (0-based, half-open).
///
/// ```
/// use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
///
/// let mut tree = FenwickTree::new(&[3, 1, 4, 1, 5]);
/// assert_eq!(tree.prefix_sum(2), Ok(8)); // 3 + 1 + 4, inclusive
/// assert_eq!(tree.range_sum(1, 3), Ok(6));
/// tree.add(1, 10).unwrap(); // a[1] += 10
/// tree.update(4, 0).unwrap(); // a[4] = 0
/// assert_eq!(tree.to_vec(), vec![3, 11, 4, 1, 0]);
/// assert_eq!(tree.range_sum(0, 4), Ok(19));
/// ```
#[derive(Debug, Clone)]
pub struct FenwickTree {
    values: Vec<i64>,
    tree: Vec<i64>,
}

impl FenwickTree {
    /// Builds the tree in O(n): start from `tree[i] = a[i]` and push each
    /// finished block sum up to the next block that covers it,
    /// `i + lowbit(i)` (instead of n separate O(log n) adds).
    pub fn new(values: &[i64]) -> Self {
        let n = values.len();
        let mut tree = vec![0; n + 1];
        tree[1..].copy_from_slice(values);
        for i in 1..=n {
            let parent = i + lowbit(i);
            if parent <= n {
                tree[parent] += tree[i];
            }
        }
        Self {
            values: values.to_vec(),
            tree,
        }
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.values.len()
    }

    /// `true` for a tree over an empty array. O(1).
    pub fn is_empty(&self) -> bool {
        self.values.is_empty()
    }

    /// `a[index]`. O(1).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn get(&self, index: usize) -> Result<i64, DsaError> {
        check_index(index, self.len())?;
        Ok(self.values[index])
    }

    /// The values as a vector. O(n). (Called `to_list` in the fixtures.)
    pub fn to_vec(&self) -> Vec<i64> {
        self.values.clone()
    }

    /// `a[index] += delta`. O(log n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn add(&mut self, index: usize, delta: i64) -> Result<(), DsaError> {
        check_index(index, self.len())?;
        self.values[index] += delta;
        let mut i = index + 1; // to the 1-based internal index
        while i <= self.len() {
            self.tree[i] += delta;
            i += lowbit(i);
        }
        Ok(())
    }

    /// `a[index] = value`, done as `add(index, value − a[index])`. O(log n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn update(&mut self, index: usize, value: i64) -> Result<(), DsaError> {
        let old = self.get(index)?;
        self.add(index, value - old)
    }

    /// `a[0] + ... + a[index]`, **inclusive** of `index`. O(log n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn prefix_sum(&self, index: usize) -> Result<i64, DsaError> {
        check_index(index, self.len())?;
        Ok(self.sum_of_first(index + 1))
    }

    /// Sum of `a[left..=right]` = prefix(right) − prefix(left − 1). O(log n).
    ///
    /// # Errors
    /// [`InvalidRange`] unless `left <= right < len`.
    pub fn range_sum(&self, left: usize, right: usize) -> Result<i64, InvalidRange> {
        check_range(left, right, self.len())?;
        Ok(self.sum_of_first(right + 1) - self.sum_of_first(left))
    }

    /// Sum of the first `count` elements (`count` = 0 gives 0).
    fn sum_of_first(&self, mut count: usize) -> i64 {
        let mut total = 0;
        while count > 0 {
            total += self.tree[count];
            count -= lowbit(count);
        }
        total
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lowbit_is_the_lowest_set_bit() {
        assert_eq!(lowbit(1), 1);
        assert_eq!(lowbit(6), 2);
        assert_eq!(lowbit(12), 4);
        assert_eq!(lowbit(16), 16);
    }

    #[test]
    fn empty_tree() {
        let mut tree = FenwickTree::new(&[]);
        assert!(tree.is_empty());
        assert!(tree.prefix_sum(0).is_err());
        assert!(tree.range_sum(0, 0).is_err());
        assert!(tree.add(0, 1).is_err());
        assert!(tree.update(0, 1).is_err());
        assert!(tree.get(0).is_err());
    }

    #[test]
    fn prefix_sum_is_inclusive() {
        let tree = FenwickTree::new(&[5, 7, 9]);
        assert_eq!(tree.prefix_sum(0), Ok(5));
        assert_eq!(tree.prefix_sum(2), Ok(21));
        assert!(tree.prefix_sum(3).is_err());
    }

    #[test]
    fn matches_brute_force_after_updates() {
        for n in [1, 7, 11, 16] {
            let mut values: Vec<i64> = (0..n as i64).map(|i| i * 3 - 7).collect();
            let mut tree = FenwickTree::new(&values);
            for step in 0..n {
                let i = (step * 5) % n;
                if step % 2 == 0 {
                    tree.add(i, 4).unwrap();
                    values[i] += 4;
                } else {
                    tree.update(i, -(step as i64)).unwrap();
                    values[i] = -(step as i64);
                }
                for l in 0..n {
                    for r in l..n {
                        assert_eq!(tree.range_sum(l, r), Ok(values[l..=r].iter().sum()));
                    }
                }
            }
            assert_eq!(tree.to_vec(), values);
        }
    }

    #[test]
    fn reversed_range_is_an_error() {
        let tree = FenwickTree::new(&[1, 2, 3]);
        assert!(tree.range_sum(2, 0).is_err());
        assert_eq!(tree.range_sum(0, 0), Ok(1));
    }
}
