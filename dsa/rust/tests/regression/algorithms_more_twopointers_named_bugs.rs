//! Named regressions for three sum. Each test name states the bug it guards
//! against.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::threesum::three_sum;

#[test]
fn three_sum_skips_duplicate_values_so_each_triplet_appears_once() {
    // Bug: without skipping equal values for i and lo, [0, 0, 0, 0, 0]
    // reports [0, 0, 0] six times.
    assert_eq!(three_sum(&[0, 0, 0, 0, 0], 0), vec![[0, 0, 0]]);
    assert_eq!(three_sum(&[-2, 0, 0, 2, 2, -2], 0), vec![[-2, 0, 2]]);
}

#[test]
fn three_sum_uses_the_target_instead_of_zero() {
    // Bug: hard-coding `sum == 0` (the LeetCode version) ignores the target.
    assert_eq!(three_sum(&[1, 2, 3, 4], 6), vec![[1, 2, 3]]);
    assert!(three_sum(&[-1, 0, 1], 5).is_empty());
}
