//! `algorithms/bitmanipulation.json`: count set bits, power of two, single
//! number and bitmask subsets. `"error"` means the call must return `Err`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{boolean, field, int, ints, list, load, result};
use dsa::algorithms::bitmanipulation::bitmasksubsets::bitmask_subsets;
use dsa::algorithms::bitmanipulation::countsetbits::count_set_bits;
use dsa::algorithms::bitmanipulation::poweroftwo::is_power_of_two;
use dsa::algorithms::bitmanipulation::singlenumber::single_number;

#[test]
fn count_set_bits_fixture() {
    let fixture = load("algorithms/bitmanipulation.json");
    for case in list(&fixture, "count_set_bits") {
        let n = int(field(case, "n"));
        assert_eq!(
            &result(count_set_bits(n)),
            field(case, "expected"),
            "count_set_bits({n})"
        );
    }
}

#[test]
fn is_power_of_two_fixture() {
    let fixture = load("algorithms/bitmanipulation.json");
    for case in list(&fixture, "is_power_of_two") {
        let n = int(field(case, "n"));
        assert_eq!(
            is_power_of_two(n),
            boolean(field(case, "expected")),
            "is_power_of_two({n})"
        );
    }
}

#[test]
fn single_number_fixture() {
    let fixture = load("algorithms/bitmanipulation.json");
    for case in list(&fixture, "single_number") {
        let array = ints(field(case, "array"));
        assert_eq!(
            &result(single_number(&array)),
            field(case, "expected"),
            "single_number({array:?})"
        );
    }
}

#[test]
fn bitmask_subsets_fixture() {
    let fixture = load("algorithms/bitmanipulation.json");
    for case in list(&fixture, "bitmask_subsets") {
        let items = ints(field(case, "items"));
        assert_eq!(
            &result(bitmask_subsets(&items)),
            field(case, "expected"),
            "bitmask_subsets({items:?})"
        );
    }
}
