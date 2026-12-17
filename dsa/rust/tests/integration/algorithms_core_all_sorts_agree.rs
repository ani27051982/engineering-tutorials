//! Sorting: all 11 sorts must agree with each other (and with
//! `slice::sort`) on seeded random inputs of many shapes, and the six
//! stable sorts must agree on the order of equal keys.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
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

type IntSort = fn(&[i64]) -> Vec<i64>;

const SORTS: [(&str, IntSort); 11] = [
    ("bubble_sort", bubble_sort::<i64>),
    ("selection_sort", selection_sort::<i64>),
    ("insertion_sort", insertion_sort::<i64>),
    ("merge_sort", merge_sort::<i64>),
    ("quick_sort", quick_sort::<i64>),
    ("heap_sort", heap_sort::<i64>),
    ("counting_sort", |xs| {
        counting_sort(xs).expect("test ranges are small")
    }),
    ("radix_sort", radix_sort),
    ("bucket_sort", bucket_sort),
    ("shell_sort", shell_sort::<i64>),
    ("tim_sort", tim_sort::<i64>),
];

/// A random input of one of several shapes: uniform, few distinct values,
/// nearly sorted, descending runs.
fn random_input(rng: &mut SplitMix64, round: usize) -> Vec<i64> {
    let len = rng.index(160);
    match round % 4 {
        0 => rng.vec(len, -5000, 5000),
        1 => rng.vec(len, 0, 3),
        2 => {
            let mut v: Vec<i64> = (0..len as i64).collect();
            for _ in 0..len / 10 {
                let (i, j) = (rng.index(len.max(1)), rng.index(len.max(1)));
                if len > 0 {
                    v.swap(i, j);
                }
            }
            v
        }
        _ => {
            let mut v = rng.vec(len, -100, 100);
            for chunk in v.chunks_mut(20) {
                chunk.sort_unstable_by(|a, b| b.cmp(a));
            }
            v
        }
    }
}

#[test]
fn all_eleven_sorts_agree_on_random_inputs() {
    let mut rng = SplitMix64::new(2024);
    for round in 0..200 {
        let input = random_input(&mut rng, round);
        let mut expected = input.clone();
        expected.sort();
        for (name, sort) in SORTS {
            assert_eq!(sort(&input), expected, "{name}, round {round}");
        }
    }
}

#[test]
fn stable_sorts_agree_on_the_order_of_equal_keys() {
    let mut rng = SplitMix64::new(77);
    for round in 0..100 {
        let len = rng.index(120);
        // (key, position): few distinct keys so ties are everywhere.
        let records: Vec<(i64, usize)> = (0..len).map(|i| (rng.range(-3, 3), i)).collect();
        let mut expected = records.clone();
        expected.sort_by_key(|r| r.0); // std's sort is stable
        let key = |r: &(i64, usize)| r.0;
        assert_eq!(
            bubble_sort_by_key(&records, key),
            expected,
            "bubble, round {round}"
        );
        assert_eq!(
            insertion_sort_by_key(&records, key),
            expected,
            "insertion, round {round}"
        );
        assert_eq!(
            merge_sort_by_key(&records, key),
            expected,
            "merge, round {round}"
        );
        assert_eq!(
            counting_sort_by_key(&records, key).unwrap(),
            expected,
            "counting, round {round}"
        );
        assert_eq!(
            radix_sort_by_key(&records, key),
            expected,
            "radix, round {round}"
        );
        assert_eq!(
            tim_sort_by_key(&records, key),
            expected,
            "tim, round {round}"
        );
    }
}
