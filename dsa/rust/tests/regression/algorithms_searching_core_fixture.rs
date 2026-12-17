//! `algorithms/searching.json`, everything except `binary_search` and
//! `lower_bound` on `cases` (in `algorithms_searching_fixture.rs`):
//! the other sorted searches on `cases`, and the keys `sorted_search`,
//! `linear_search`, `search_rotated`, `ternary_search`, `integer_sqrt`,
//! `ship_within_days` and `min_eating_speed`. "Not found" (`None`) is
//! `-1`; `Err` and inputs a Rust type cannot hold (a negative `n`, size
//! or day count) are `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::{name, or_error};
use crate::support::{field, index_or_minus_one, int, ints, list, load, text};
use dsa::algorithms::searching::binarysearch::{binary_search, lower_bound, search_rotated};
use dsa::algorithms::searching::binarysearchonanswer::{
    integer_sqrt, min_eating_speed, ship_within_days,
};
use dsa::algorithms::searching::exponentialsearch::exponential_search;
use dsa::algorithms::searching::interpolationsearch::interpolation_search;
use dsa::algorithms::searching::jumpsearch::jump_search;
use dsa::algorithms::searching::linearsearch::linear_search;
use dsa::algorithms::searching::ternarysearch::ternary_search;
use serde_json::Value;

/// A search over a sorted `i64` slice, as the fixture sees it.
type SortedSearch = fn(&[i64], i64) -> Option<usize>;

/// The algorithms of `sorted_search_algorithms`, by fixture name.
const SORTED_SEARCHES: [(&str, SortedSearch); 4] = [
    ("binary_search", |xs, t| binary_search(xs, &t)),
    ("jump_search", |xs, t| jump_search(xs, &t)),
    ("interpolation_search", interpolation_search),
    ("exponential_search", |xs, t| exponential_search(xs, &t)),
];

/// A JSON list of non-negative integers as `u64`s, or `None` if one is
/// negative (unrepresentable, so the case is an error).
fn sizes(value: &Value) -> Option<Vec<u64>> {
    ints(value)
        .into_iter()
        .map(|x| u64::try_from(x).ok())
        .collect()
}

#[test]
fn sorted_search_list_names_the_rust_functions() {
    let fixture = load("algorithms/searching.json");
    let listed: Vec<&str> = list(&fixture, "sorted_search_algorithms")
        .iter()
        .map(text)
        .collect();
    let ours: Vec<&str> = SORTED_SEARCHES.iter().map(|(n, _)| *n).collect();
    assert_eq!(listed, ours);
}

#[test]
fn other_sorted_searches_on_the_original_cases() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "cases") {
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        for (search_name, search) in &SORTED_SEARCHES[1..] {
            assert_eq!(
                index_or_minus_one(search(&array, target)),
                *field(case, "binary_search"),
                "cases/{search_name}/{}",
                name(case)
            );
        }
    }
}

#[test]
fn sorted_search_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "sorted_search") {
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        for (search_name, search) in SORTED_SEARCHES {
            assert_eq!(
                index_or_minus_one(search(&array, target)),
                *field(case, "expected"),
                "sorted_search/{search_name}/{}",
                name(case)
            );
        }
        assert_eq!(
            lower_bound(&array, &target) as i64,
            int(field(case, "lower_bound")),
            "sorted_search/lower_bound/{}",
            name(case)
        );
    }
}

#[test]
fn linear_search_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "linear_search") {
        let array = ints(field(case, "array"));
        assert_eq!(
            index_or_minus_one(linear_search(&array, &int(field(case, "target")))),
            *field(case, "expected"),
            "linear_search/{}",
            name(case)
        );
    }
}

#[test]
fn search_rotated_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "search_rotated") {
        let array = ints(field(case, "array"));
        assert_eq!(
            index_or_minus_one(search_rotated(&array, &int(field(case, "target")))),
            *field(case, "expected"),
            "search_rotated/{}",
            name(case)
        );
    }
}

#[test]
fn ternary_search_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "ternary_search") {
        let array = ints(field(case, "array"));
        let got = or_error(Some(array), |a| ternary_search(&a).map(Value::from));
        assert_eq!(
            got,
            *field(case, "expected"),
            "ternary_search/{}",
            name(case)
        );
    }
}

#[test]
fn integer_sqrt_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "integer_sqrt") {
        let n = u64::try_from(int(field(case, "n"))).ok();
        let got = or_error(n, |n| Ok::<_, ()>(Value::from(integer_sqrt(n))));
        assert_eq!(got, *field(case, "expected"), "integer_sqrt/{case}");
    }
}

#[test]
fn ship_within_days_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "ship_within_days") {
        let inputs =
            sizes(field(case, "weights")).zip(u64::try_from(int(field(case, "days"))).ok());
        let got = or_error(inputs, |(weights, days)| {
            ship_within_days(&weights, days).map(Value::from)
        });
        assert_eq!(
            got,
            *field(case, "expected"),
            "ship_within_days/{}",
            name(case)
        );
    }
}

#[test]
fn min_eating_speed_fixture() {
    let fixture = load("algorithms/searching.json");
    for case in list(&fixture, "min_eating_speed") {
        let inputs = sizes(field(case, "piles")).zip(u64::try_from(int(field(case, "h"))).ok());
        let got = or_error(inputs, |(piles, h)| {
            min_eating_speed(&piles, h).map(Value::from)
        });
        assert_eq!(
            got,
            *field(case, "expected"),
            "min_eating_speed/{}",
            name(case)
        );
    }
}
