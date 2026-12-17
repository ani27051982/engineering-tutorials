//! Named regressions for the divide-and-conquer lessons. Each test name
//! states the bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use crate::support::with_small_stack;
use dsa::algorithms::divideandconquer::closestpair::closest_pair;
use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;
use dsa::algorithms::divideandconquer::quickselect::quickselect;
use dsa::algorithms::divideandconquer::strassen::strassen;

#[test]
fn inversions_do_not_count_equal_values() {
    // Bug: `<` instead of `<=` in the merge takes the right element on a
    // tie and counts equal pairs: [2, 2, 2, 2] would give 6.
    assert_eq!(merge_sort_count_inversions(&[2, 2, 2, 2]).inversions, 0);
}

#[test]
fn inversions_add_every_remaining_left_element() {
    // Bug: adding 1 instead of len(left) - i when taking from the right
    // counts [3, 4, 1, 2] as 2 instead of 4.
    assert_eq!(merge_sort_count_inversions(&[3, 4, 1, 2]).inversions, 4);
}

#[test]
fn quickselect_k_is_one_based() {
    // Bug: treating k as 0-based returns the second smallest for k = 1 and
    // fails for k = len.
    assert_eq!(quickselect(&[5, 1, 4], 1), Ok(1));
    assert_eq!(quickselect(&[5, 1, 4], 3), Ok(5));
}

#[test]
fn quickselect_terminates_on_all_equal_input() {
    // Bug: a Hoare-style partition that never moves its pointers loops
    // forever on equal values. Lomuto always places the pivot.
    with_small_stack(|| {
        assert_eq!(quickselect(&[7; 5000], 2500), Ok(7));
    });
}

#[test]
fn closest_pair_checks_pairs_straddling_the_split() {
    // Bug: returning min(left, right) without the strip misses (3,0)-(4,0).
    let points = [(0, 0), (1, 10), (3, 0), (4, 0), (6, 10), (7, 0)];
    assert_eq!(closest_pair(&points), Ok(1));
}

#[test]
fn closest_pair_returns_the_exact_squared_distance() {
    // Bug: returning the root (a float) loses exactness: 2 is not √2.
    assert_eq!(closest_pair(&[(0, 0), (1, 1)]), Ok(2));
}

#[test]
fn strassen_strips_the_padding() {
    // Bug: returning the padded 4x4 product for a 3x3 input.
    let a = vec![vec![1, 2, 3], vec![4, 5, 6], vec![7, 8, 9]];
    let product = strassen(&a, &a).unwrap();
    assert_eq!(product.len(), 3);
    assert!(product.iter().all(|row| row.len() == 3));
    assert_eq!(product[2], vec![102, 126, 150]);
}

#[test]
fn strassen_c22_signs_are_right() {
    // Bug: C22 = M1 + M2 + M3 + M6 (sign error) breaks the bottom-right entry.
    let a = vec![vec![1, 2], vec![3, 4]];
    let b = vec![vec![5, 6], vec![7, 8]];
    assert_eq!(strassen(&a, &b).unwrap()[1][1], 50);
}
