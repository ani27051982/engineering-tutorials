//! Sorting + searching: every sort's output must be a valid input for
//! binary search, lower bound and linear search, for every element it
//! contains.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::searching::binarysearch::{binary_search, lower_bound};
use dsa::algorithms::searching::linearsearch::linear_search;
use dsa::algorithms::sorting::countingsort::counting_sort;
use dsa::algorithms::sorting::heapsort::heap_sort;
use dsa::algorithms::sorting::insertionsort::insertion_sort;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::algorithms::sorting::quicksort::quick_sort;

type Sorter = fn(&[i64]) -> Vec<i64>;

/// The sorts this scenario covers. A new sort gets its own integration file
/// rather than a new row here, so this file has a single owner.
fn sorters() -> [(&'static str, Sorter); 5] {
    [
        ("insertion_sort", insertion_sort::<i64>),
        ("merge_sort", merge_sort::<i64>),
        ("quick_sort", quick_sort::<i64>),
        ("heap_sort", heap_sort::<i64>),
        ("counting_sort", |xs| {
            counting_sort(xs).expect("test range is small")
        }),
    ]
}

#[test]
fn every_sorted_element_is_found_at_its_leftmost_index() {
    let mut rng = SplitMix64::new(2024);
    for round in 0..40 {
        let len = rng.index(60);
        // A narrow value range guarantees plenty of duplicates.
        let input = rng.vec(len, -20, 20);
        for (name, sort) in sorters() {
            let sorted = sort(&input);
            for (position, value) in sorted.iter().enumerate() {
                let found = binary_search(&sorted, value)
                    .unwrap_or_else(|| panic!("{name} round {round}: {value} not found"));
                // Leftmost: same value, and nothing equal before it.
                assert_eq!(sorted[found], *value);
                assert!(found <= position);
                assert!(
                    found == 0 || sorted[found - 1] < *value,
                    "{name}: not leftmost"
                );
                assert_eq!(lower_bound(&sorted, value), found, "{name}");
                assert_eq!(linear_search(&sorted, value), Some(found), "{name}");
            }
        }
    }
}

#[test]
fn absent_values_report_their_insertion_point() {
    let mut rng = SplitMix64::new(7);
    for _ in 0..40 {
        let len = rng.index(40);
        // Only even numbers, so every odd probe is absent.
        let input: Vec<i64> = rng.vec(len, -30, 30).into_iter().map(|x| x * 2).collect();
        for (name, sort) in sorters() {
            let sorted = sort(&input);
            for probe in (-61..=61).step_by(2) {
                assert_eq!(binary_search(&sorted, &probe), None, "{name}");
                let at = lower_bound(&sorted, &probe);
                // Inserting at `at` keeps the vector sorted.
                assert!(at == 0 || sorted[at - 1] < probe, "{name}");
                assert!(at == sorted.len() || sorted[at] > probe, "{name}");
            }
        }
    }
}

#[test]
fn all_sorts_agree_with_each_other() {
    let mut rng = SplitMix64::new(99);
    for _ in 0..30 {
        let len = rng.index(200);
        let input = rng.vec(len, -1_000, 1_000);
        let reference = merge_sort(&input);
        for (name, sort) in sorters() {
            assert_eq!(sort(&input), reference, "{name}");
        }
    }
}
