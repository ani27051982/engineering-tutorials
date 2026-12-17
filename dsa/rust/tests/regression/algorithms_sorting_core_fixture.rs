//! `algorithms/sorting.json`, the keys added for the full sorting
//! category: `extra_cases` (all 11 sorts), `wide_range_cases` (every sort
//! in `wide_range_algorithms`), `stability_cases` (every sort in
//! `stable_algorithms`, through its `_by_key` function), plus the original
//! `cases` for the six sorts added with them. (`cases` for the first five
//! sorts stays in `algorithms_sorting_fixture.rs`.)
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::name;
use crate::support::{check_sorting_fixture, field, int, ints, list, load, text, Sorter};
use dsa::algorithms::sorting::bubblesort::{bubble_sort, bubble_sort_by_key};
use dsa::algorithms::sorting::bucketsort::bucket_sort;
use dsa::algorithms::sorting::countingsort::{counting_sort, counting_sort_by_key};
use dsa::algorithms::sorting::heapsort::heap_sort;
use dsa::algorithms::sorting::insertionsort::{insertion_sort, insertion_sort_by_key};
use dsa::algorithms::sorting::mergesort::{merge_sort, merge_sort_by_key};
use dsa::algorithms::sorting::quicksort::quick_sort;
use dsa::algorithms::sorting::radixsort::{radix_sort, radix_sort_by_key};
use dsa::algorithms::sorting::selectionsort::selection_sort;
use dsa::algorithms::sorting::shellsort::shell_sort;
use dsa::algorithms::sorting::timsort::{tim_sort, tim_sort_by_key};
use serde_json::Value;

/// Every sort of the category, under its fixture name.
const ALL_SORTERS: [(&str, Sorter); 11] = [
    ("bubble_sort", bubble_sort::<i64>),
    ("selection_sort", selection_sort::<i64>),
    ("insertion_sort", insertion_sort::<i64>),
    ("merge_sort", merge_sort::<i64>),
    ("quick_sort", quick_sort::<i64>),
    ("heap_sort", heap_sort::<i64>),
    ("counting_sort", |xs| {
        counting_sort(xs).expect("fixture values have a small range")
    }),
    ("radix_sort", radix_sort),
    ("bucket_sort", bucket_sort),
    ("shell_sort", shell_sort::<i64>),
    ("tim_sort", tim_sort::<i64>),
];

/// A `[key, tag]` record of `stability_cases`.
type Record = (i64, String);

/// A stable sort ordering records by key only.
type RecordSorter = fn(&[Record]) -> Vec<Record>;

/// The stable sorts, each called through its key-only API.
const STABLE_SORTERS: [(&str, RecordSorter); 6] = [
    ("bubble_sort", |rs| bubble_sort_by_key(rs, |r| r.0)),
    ("insertion_sort", |rs| insertion_sort_by_key(rs, |r| r.0)),
    ("merge_sort", |rs| merge_sort_by_key(rs, |r| r.0)),
    ("counting_sort", |rs| {
        counting_sort_by_key(rs, |r| r.0).expect("small key range")
    }),
    ("radix_sort", |rs| radix_sort_by_key(rs, |r| r.0)),
    ("tim_sort", |rs| tim_sort_by_key(rs, |r| r.0)),
];

/// The names listed under `key` (for example `"stable_algorithms"`).
fn names(fixture: &Value, key: &str) -> Vec<String> {
    list(fixture, key)
        .iter()
        .map(|v| text(v).to_owned())
        .collect()
}

/// Runs each sort named in `who` over every `{name, input, expected}` case
/// under `key`, checking the input is not mutated.
fn check_cases(key: &str, who: &[String]) {
    let fixture = load("algorithms/sorting.json");
    let cases = list(&fixture, key);
    assert!(!cases.is_empty(), "sorting.json/{key} is empty");
    for sort_name in who {
        let (_, sort) = ALL_SORTERS
            .iter()
            .find(|(n, _)| n == sort_name)
            .unwrap_or_else(|| panic!("no Rust sort called {sort_name}"));
        for case in cases {
            let input = ints(field(case, "input"));
            let snapshot = input.clone();
            assert_eq!(
                sort(&input),
                ints(field(case, "expected")),
                "{key}/{sort_name}/{}",
                name(case)
            );
            assert_eq!(input, snapshot, "{sort_name} mutated its input");
        }
    }
}

fn records(value: &Value) -> Vec<Record> {
    value
        .as_array()
        .expect("a list of records")
        .iter()
        .map(|r| (int(&r[0]), text(&r[1]).to_owned()))
        .collect()
}

#[test]
fn fixture_lists_name_exactly_the_rust_sorts() {
    let fixture = load("algorithms/sorting.json");
    let all: Vec<String> = ALL_SORTERS.iter().map(|(n, _)| n.to_string()).collect();
    assert_eq!(names(&fixture, "algorithms"), all);
    let stable: Vec<String> = STABLE_SORTERS.iter().map(|(n, _)| n.to_string()).collect();
    assert_eq!(names(&fixture, "stable_algorithms"), stable);
    for wide in names(&fixture, "wide_range_algorithms") {
        assert!(all.contains(&wide), "{wide}");
    }
}

#[test]
fn original_cases_for_the_six_new_sorts() {
    check_sorting_fixture(&[
        ("bubble_sort", bubble_sort::<i64>),
        ("selection_sort", selection_sort::<i64>),
        ("radix_sort", radix_sort),
        ("bucket_sort", bucket_sort),
        ("shell_sort", shell_sort::<i64>),
        ("tim_sort", tim_sort::<i64>),
    ]);
}

#[test]
fn extra_cases_for_every_sort() {
    let fixture = load("algorithms/sorting.json");
    check_cases("extra_cases", &names(&fixture, "algorithms"));
}

#[test]
fn wide_range_cases_for_every_listed_sort() {
    let fixture = load("algorithms/sorting.json");
    check_cases(
        "wide_range_cases",
        &names(&fixture, "wide_range_algorithms"),
    );
}

#[test]
fn stability_cases_for_every_stable_sort() {
    let fixture = load("algorithms/sorting.json");
    for case in list(&fixture, "stability_cases") {
        let input = records(field(case, "records"));
        let expected = records(field(case, "expected"));
        for (sort_name, sort) in STABLE_SORTERS {
            assert_eq!(
                sort(&input),
                expected,
                "stability/{sort_name}/{}",
                name(case)
            );
        }
    }
}
