//! # Segment tree (range sum and range minimum, point assignment)
//!
//! A binary tree over the array stored in two flat vectors (`sums`, `mins`)
//! the way a heap is: node 1 covers `[0, n − 1]`; node `k` covering
//! `[lo, hi]` has children `2k` and `2k + 1` covering `[lo, mid]` and
//! `[mid + 1, hi]` with `mid = (lo + hi) / 2`; a leaf covers one element.
//! Every node stores the sum and the minimum of its range.
//!
//! * **Query** `[l, r]`: a node whose range lies inside `[l, r]` answers
//!   from its stored values; otherwise ask the child (or both children) that
//!   overlap the query. At most two nodes per level do real work: O(log n).
//! * **Update** `a[i] = value`: replace the leaf, then recompute ("pull")
//!   every ancestor from its two children: O(log n). It is an
//!   **assignment**; adding the value to the old one is a classic bug.
//!
//! `4n` slots are always enough for this recursive layout, whatever `n`
//! (a power of two needs only `2n`, the worst cases need just under `4n`).
//!
//! | Operation | Time |
//! |---|---|
//! | build | O(n) |
//! | `range_sum`, `range_min`, `update` | O(log n) |
//! | `get`, `len` | O(1) |
//!
//! Author: Animesh Kumar Dubey

use super::{check_index, check_range, InvalidRange};
use crate::DsaError;

/// A segment tree over `i64` values with range sum, range minimum and point
/// assignment.
///
/// Invariant: for every node `k` covering `[lo, hi]`, `sums[k]` and
/// `mins[k]` are the sum and minimum of `values[lo..=hi]`.
///
/// ```
/// use dsa::datastructures::rangequery::segmenttree::SegmentTree;
///
/// let mut tree = SegmentTree::new(&[5, 2, 8, 1, 9]);
/// assert_eq!(tree.range_sum(1, 3), Ok(11));
/// assert_eq!(tree.range_min(0, 2), Ok(2));
/// tree.update(3, 10).unwrap(); // a[3] = 10, not += 10
/// assert_eq!(tree.range_sum(1, 3), Ok(20));
/// assert_eq!(tree.range_min(2, 4), Ok(8));
/// ```
#[derive(Debug, Clone)]
pub struct SegmentTree {
    values: Vec<i64>,
    sums: Vec<i64>,
    mins: Vec<i64>,
}

impl SegmentTree {
    /// Builds the tree bottom-up from `values`. O(n).
    pub fn new(values: &[i64]) -> Self {
        let n = values.len();
        let slots = 4 * n.max(1);
        let mut tree = Self {
            values: values.to_vec(),
            sums: vec![0; slots],
            mins: vec![0; slots],
        };
        if n > 0 {
            tree.build(1, 0, n - 1);
        }
        tree
    }

    /// Number of elements. O(1). (Called `size` in the fixtures.)
    pub fn len(&self) -> usize {
        self.values.len()
    }

    /// `true` for a tree over an empty array. O(1).
    pub fn is_empty(&self) -> bool {
        self.values.is_empty()
    }

    /// `a[index]`. O(1): a plain copy of the values is kept.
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

    /// Sets `a[index] = value` (assignment, not increment). O(log n).
    ///
    /// # Errors
    /// [`DsaError::IndexOutOfBounds`] unless `index < len`.
    pub fn update(&mut self, index: usize, value: i64) -> Result<(), DsaError> {
        check_index(index, self.len())?;
        self.values[index] = value;
        let last = self.len() - 1;
        self.assign(1, 0, last, index, value);
        Ok(())
    }

    /// Sum of `a[left..=right]`. O(log n).
    ///
    /// # Errors
    /// [`InvalidRange`] unless `left <= right < len`.
    pub fn range_sum(&self, left: usize, right: usize) -> Result<i64, InvalidRange> {
        check_range(left, right, self.len())?;
        Ok(self.query(1, 0, self.len() - 1, left, right).0)
    }

    /// Minimum of `a[left..=right]`. O(log n).
    ///
    /// # Errors
    /// [`InvalidRange`] unless `left <= right < len`.
    pub fn range_min(&self, left: usize, right: usize) -> Result<i64, InvalidRange> {
        check_range(left, right, self.len())?;
        Ok(self.query(1, 0, self.len() - 1, left, right).1)
    }

    /// Recomputes node `k` from its two children.
    fn pull(&mut self, k: usize) {
        self.sums[k] = self.sums[2 * k] + self.sums[2 * k + 1];
        self.mins[k] = self.mins[2 * k].min(self.mins[2 * k + 1]);
    }

    fn build(&mut self, k: usize, lo: usize, hi: usize) {
        if lo == hi {
            self.sums[k] = self.values[lo];
            self.mins[k] = self.values[lo];
            return;
        }
        let mid = (lo + hi) / 2;
        self.build(2 * k, lo, mid);
        self.build(2 * k + 1, mid + 1, hi);
        self.pull(k);
    }

    fn assign(&mut self, k: usize, lo: usize, hi: usize, index: usize, value: i64) {
        if lo == hi {
            self.sums[k] = value;
            self.mins[k] = value;
            return;
        }
        let mid = (lo + hi) / 2;
        if index <= mid {
            self.assign(2 * k, lo, mid, index, value);
        } else {
            self.assign(2 * k + 1, mid + 1, hi, index, value);
        }
        self.pull(k);
    }

    /// `(sum, min)` of `[left, right] ∩ [lo, hi]`; the caller guarantees the
    /// intersection is not empty, so there is no identity value to invent.
    fn query(&self, k: usize, lo: usize, hi: usize, left: usize, right: usize) -> (i64, i64) {
        if left <= lo && hi <= right {
            return (self.sums[k], self.mins[k]);
        }
        let mid = (lo + hi) / 2;
        if right <= mid {
            return self.query(2 * k, lo, mid, left, right);
        }
        if left > mid {
            return self.query(2 * k + 1, mid + 1, hi, left, right);
        }
        let (s1, m1) = self.query(2 * k, lo, mid, left, right);
        let (s2, m2) = self.query(2 * k + 1, mid + 1, hi, left, right);
        (s1 + s2, m1.min(m2))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn brute(values: &[i64], l: usize, r: usize) -> (i64, i64) {
        let slice = &values[l..=r];
        (slice.iter().sum(), *slice.iter().min().unwrap())
    }

    #[test]
    fn empty_tree_rejects_every_range() {
        let mut tree = SegmentTree::new(&[]);
        assert!(tree.is_empty());
        assert!(tree.range_sum(0, 0).is_err());
        assert!(tree.range_min(0, 0).is_err());
        assert!(tree.update(0, 1).is_err());
        assert!(tree.get(0).is_err());
        assert!(tree.to_vec().is_empty());
    }

    #[test]
    fn every_range_matches_brute_force_for_odd_lengths() {
        for n in [1, 2, 7, 11] {
            let values: Vec<i64> = (0..n as i64).map(|i| (i * 37 % 11) - 5).collect();
            let tree = SegmentTree::new(&values);
            for l in 0..n {
                for r in l..n {
                    let (sum, min) = brute(&values, l, r);
                    assert_eq!(tree.range_sum(l, r), Ok(sum), "n={n} [{l},{r}]");
                    assert_eq!(tree.range_min(l, r), Ok(min), "n={n} [{l},{r}]");
                }
            }
        }
    }

    #[test]
    fn update_is_assignment_not_increment() {
        let mut tree = SegmentTree::new(&[1, 2, 3]);
        tree.update(1, 10).unwrap();
        tree.update(1, 10).unwrap();
        assert_eq!(tree.get(1), Ok(10));
        assert_eq!(tree.range_sum(0, 2), Ok(14));
        assert_eq!(tree.range_min(0, 2), Ok(1));
        tree.update(0, -4).unwrap();
        assert_eq!(tree.range_min(0, 2), Ok(-4));
        assert_eq!(tree.to_vec(), vec![-4, 10, 3]);
    }

    #[test]
    fn bad_ranges_are_errors() {
        let tree = SegmentTree::new(&[1, 2, 3]);
        assert_eq!(
            tree.range_sum(2, 1),
            Err(InvalidRange {
                left: 2,
                right: 1,
                len: 3
            })
        );
        assert!(tree.range_min(0, 3).is_err());
        assert_eq!(tree.range_sum(2, 2), Ok(3));
    }
}
