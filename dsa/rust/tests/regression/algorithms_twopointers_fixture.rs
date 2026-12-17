//! `algorithms/twopointers.json`: pair sum (`[i, j]` or `[]`), remove
//! duplicates, valid palindrome and container with most water.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{boolean, field, int, ints, list, load, text, u64s};
use dsa::algorithms::twopointers::containerwithmostwater::max_area;
use dsa::algorithms::twopointers::pairsum::pair_sum;
use dsa::algorithms::twopointers::removeduplicates::remove_duplicates;
use dsa::algorithms::twopointers::validpalindrome::is_palindrome;

#[test]
fn pair_sum_fixture() {
    let fixture = load("algorithms/twopointers.json");
    for case in list(&fixture, "pair_sum") {
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        // The fixture writes a pair as [i, j] and "no pair" as [].
        let got: Vec<i64> =
            pair_sum(&array, target).map_or_else(Vec::new, |(i, j)| vec![i as i64, j as i64]);
        assert_eq!(
            got,
            ints(field(case, "expected")),
            "pair_sum({array:?}, {target})"
        );
    }
}

#[test]
fn remove_duplicates_fixture() {
    let fixture = load("algorithms/twopointers.json");
    for case in list(&fixture, "remove_duplicates") {
        let array = ints(field(case, "array"));
        assert_eq!(
            remove_duplicates(&array),
            ints(field(case, "expected")),
            "{array:?}"
        );
    }
}

#[test]
fn is_palindrome_fixture() {
    let fixture = load("algorithms/twopointers.json");
    for case in list(&fixture, "is_palindrome") {
        let input = text(field(case, "text"));
        let expected = boolean(field(case, "expected"));
        assert_eq!(is_palindrome(input), expected, "is_palindrome({input:?})");
    }
}

#[test]
fn max_area_fixture() {
    let fixture = load("algorithms/twopointers.json");
    for case in list(&fixture, "max_area") {
        let heights = u64s(field(case, "heights"));
        assert_eq!(
            max_area(&heights) as i64,
            int(field(case, "expected")),
            "{heights:?}"
        );
    }
}
