//! Named regressions for the bit manipulation lessons. Each test name
//! states the bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::bitmanipulation::bitmasksubsets::bitmask_subsets;
use dsa::algorithms::bitmanipulation::countsetbits::count_set_bits;
use dsa::algorithms::bitmanipulation::poweroftwo::is_power_of_two;
use dsa::algorithms::bitmanipulation::singlenumber::single_number;

#[test]
fn count_set_bits_rejects_negatives_instead_of_looping_forever() {
    // Bug: an arithmetic right shift of -1 stays -1 forever.
    assert!(count_set_bits(-1).is_err());
    assert!(count_set_bits(1 << 31).is_err());
}

#[test]
fn zero_is_not_a_power_of_two() {
    // Bug: `n & (n - 1) == 0` alone accepts 0.
    assert!(!is_power_of_two(0));
    assert!(!is_power_of_two(-(1 << 31)));
}

#[test]
fn single_number_accumulator_starts_at_zero() {
    // Bug: acc = nums[0] then XOR every element cancels nums[0] and
    // returns 0 here.
    assert_eq!(single_number(&[6, 3, 3]), Ok(6));
}

#[test]
fn bitmask_subsets_read_bit_i_for_item_i_and_include_the_full_set() {
    // Bugs: reading bit n-1-i reverses the elements ([2, 1] at mask 3);
    // `mask < 2^n - 1` drops the last subset.
    let subsets = bitmask_subsets(&[1, 2]).unwrap();
    assert_eq!(subsets[3], vec![1, 2]);
    assert_eq!(subsets.len(), 4);
}
