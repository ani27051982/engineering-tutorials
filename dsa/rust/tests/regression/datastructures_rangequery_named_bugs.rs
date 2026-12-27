//! Named regressions for the segment tree and the Fenwick tree.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
use dsa::datastructures::rangequery::segmenttree::SegmentTree;

#[test]
fn segment_tree_update_is_assignment_not_increment() {
    // Bug: adding the new value to the leaf; updating the same index twice
    // then doubles it.
    let mut tree = SegmentTree::new(&[1, 2, 3, 4]);
    tree.update(2, 10).unwrap();
    tree.update(2, 10).unwrap();
    assert_eq!(tree.get(2), Ok(10));
    assert_eq!(tree.range_sum(0, 3), Ok(17));
}

#[test]
fn fenwick_prefix_sum_is_inclusive() {
    // Bug: prefix_sum(i) summing a[0..i) (exclusive) is off by one element.
    let tree = FenwickTree::new(&[4, 5, 6]);
    assert_eq!(tree.prefix_sum(0), Ok(4));
    assert_eq!(tree.prefix_sum(1), Ok(9));
    assert_eq!(tree.prefix_sum(2), Ok(15));
}

#[test]
fn range_query_non_power_of_two_length() {
    // Bug: a tree sized 2n, or a Fenwick loop bounded by a power of two,
    // breaks for n = 7 and n = 11.
    for n in [7_usize, 11] {
        let values: Vec<i64> = (1..=n as i64).map(|x| x * x - 10).collect();
        let segment = SegmentTree::new(&values);
        let fenwick = FenwickTree::new(&values);
        for l in 0..n {
            for r in l..n {
                let sum: i64 = values[l..=r].iter().sum();
                let min = *values[l..=r].iter().min().unwrap();
                assert_eq!(segment.range_sum(l, r), Ok(sum));
                assert_eq!(segment.range_min(l, r), Ok(min));
                assert_eq!(fenwick.range_sum(l, r), Ok(sum));
            }
        }
    }
}

#[test]
fn fenwick_update_delta_needs_64_bits() {
    // Bug: value - a[i] computed in 32 bits; the change from -2e9 to 2e9
    // wraps and breaks every later sum.
    let mut tree = FenwickTree::new(&[-2_000_000_000, 1]);
    tree.update(0, 2_000_000_000).unwrap();
    assert_eq!(tree.range_sum(0, 1), Ok(2_000_000_001));
}
