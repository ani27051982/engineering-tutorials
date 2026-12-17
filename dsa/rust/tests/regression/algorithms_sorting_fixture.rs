//! `algorithms/sorting.json`: every case runs against every sort in
//! [`SORTERS`], and no sort may mutate its input.
//!
//! This file covers the sorts that existed when the category was split into
//! one folder per algorithm. A new sort adds its own file, for example
//! `algorithms_sorting_bubblesort_fixture.rs`, that calls
//! `crate::support::check_sorting_fixture` with its own table, instead of
//! editing this one.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{check_sorting_fixture, Sorter};
use dsa::algorithms::sorting::countingsort::counting_sort;
use dsa::algorithms::sorting::heapsort::heap_sort;
use dsa::algorithms::sorting::insertionsort::insertion_sort;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::algorithms::sorting::quicksort::quick_sort;

/// The sorts checked by this file.
const SORTERS: [(&str, Sorter); 5] = [
    ("insertion_sort", insertion_sort::<i64>),
    ("merge_sort", merge_sort::<i64>),
    ("quick_sort", quick_sort::<i64>),
    ("heap_sort", heap_sort::<i64>),
    ("counting_sort", |xs| {
        counting_sort(xs).expect("fixture values have a small range")
    }),
];

#[test]
fn sorting_fixture() {
    check_sorting_fixture(&SORTERS);
}
