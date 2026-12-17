//! Segment tree + Fenwick tree + a plain array: on seeded random point
//! updates (assignments and increments) both trees must agree with brute
//! force on random range sums, and the segment tree on range minimums.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
use dsa::datastructures::rangequery::segmenttree::SegmentTree;

#[test]
fn segment_tree_and_fenwick_agree_with_brute_force() {
    let mut rng = SplitMix64::new(401);
    for _ in 0..30 {
        let n = 1 + rng.index(40);
        let mut values = rng.vec(n, -50, 50);
        let mut segment = SegmentTree::new(&values);
        let mut fenwick = FenwickTree::new(&values);
        for _ in 0..200 {
            let i = rng.index(n);
            match rng.index(3) {
                0 => {
                    let value = rng.range(-50, 50);
                    values[i] = value;
                    segment.update(i, value).unwrap();
                    fenwick.update(i, value).unwrap();
                }
                1 => {
                    let delta = rng.range(-10, 10);
                    values[i] += delta;
                    segment.update(i, values[i]).unwrap();
                    fenwick.add(i, delta).unwrap();
                }
                _ => {
                    let (a, b) = (rng.index(n), rng.index(n));
                    let (l, r) = (a.min(b), a.max(b));
                    let window = &values[l..=r];
                    let sum: i64 = window.iter().sum();
                    assert_eq!(segment.range_sum(l, r), Ok(sum));
                    assert_eq!(fenwick.range_sum(l, r), Ok(sum));
                    assert_eq!(segment.range_min(l, r), Ok(*window.iter().min().unwrap()));
                    assert_eq!(fenwick.prefix_sum(r), Ok(values[..=r].iter().sum()));
                }
            }
        }
        assert_eq!(segment.to_vec(), values);
        assert_eq!(fenwick.to_vec(), values);
    }
}
