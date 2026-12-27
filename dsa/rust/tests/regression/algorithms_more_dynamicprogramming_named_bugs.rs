//! Named regressions for the phase-2 dynamic programming lessons (LIS, edit
//! distance, matrix chain) and the 0/1 knapsack. Each test name states the bug it guards
//! against; the comment says how the buggy version would fail.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;
use dsa::algorithms::dynamicprogramming::knapsack::knapsack;
use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::{lis_length, lis_sequence};
use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;

#[test]
fn lis_is_strict_so_equal_values_do_not_extend_it() {
    // Bug: `<=` in the DP, or upper bound (bisect_right) in patience
    // sorting, counts [7, 7, 7, 7] as length 4.
    assert_eq!(lis_length(&[7, 7, 7, 7]), 1);
    assert_eq!(lis_sequence(&[7, 7, 7, 7]), vec![7]);
}

#[test]
fn lis_sequence_is_canonical_not_patience_reconstruction() {
    // Bug: rebuilding the sequence from the patience piles gives
    // [2, 3, 7, 18], a valid LIS but not the one with the smallest indices.
    assert_eq!(
        lis_sequence(&[10, 9, 2, 5, 3, 7, 101, 18]),
        vec![2, 5, 7, 101]
    );
}

#[test]
fn edit_distance_initialises_first_row_and_column() {
    // Bug: a table full of zeros makes the distance to "" zero.
    assert_eq!(edit_distance("abc", ""), 3);
    assert_eq!(edit_distance("", "abcd"), 4);
}

#[test]
fn edit_distance_substitution_costs_one_and_is_case_sensitive() {
    // Bugs: substitution charged as delete + insert (2); case folding (0).
    assert_eq!(edit_distance("kitten", "sitten"), 1);
    assert_eq!(edit_distance("A", "a"), 1);
}

#[test]
fn matrix_chain_takes_the_first_minimising_split() {
    // Bug: `<=` when comparing costs keeps the LAST minimising k and gives
    // "((A1A2)A3)" for three equal square matrices.
    let best = matrix_chain(&[10, 10, 10, 10]).unwrap();
    assert_eq!(best.parenthesization, "(A1(A2A3))");
}

#[test]
fn matrix_chain_uses_dims_k_as_the_shared_dimension() {
    // Bug: an off-by-one between matrix index and dims index prices the
    // split with the wrong dimension (correct answer 4500, not 27000).
    let best = matrix_chain(&[10, 30, 5, 60]).unwrap();
    assert_eq!(best.cost, 4500);
    assert_eq!(best.parenthesization, "((A1A2)A3)");
}

#[test]
fn knapsack_total_above_32_bits() {
    // Bug: a 32-bit table wraps the total of two items worth 2e9 each and
    // answers 2e9, the value of one item.
    assert_eq!(
        knapsack(&[1, 1], &[2_000_000_000, 2_000_000_000], 2),
        Ok(4_000_000_000)
    );
}

#[test]
fn matrix_chain_overflowing_split_is_not_chosen() {
    // Bug: a split that costs 2^66 wraps to 0 and is chosen as the cheapest.
    let best = matrix_chain(&[1, 4_194_304, 4_194_304, 4_194_304]).unwrap();
    assert_eq!(best.cost, 35_184_372_088_832);
    assert_eq!(best.parenthesization, "((A1A2)A3)");
}
