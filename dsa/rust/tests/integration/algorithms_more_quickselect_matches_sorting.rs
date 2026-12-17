//! Quickselect against the sorting lessons: the k-th smallest value equals
//! `merge_sort(items)[k - 1]` for every k, and the inversion-counting merge
//! sort of divide and conquer sorts exactly like the sorting lessons while
//! its count matches the O(n²) definition.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;
use dsa::algorithms::divideandconquer::quickselect::quickselect;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::algorithms::sorting::quicksort::quick_sort;

#[test]
fn more_quickselect_equals_sorted_position_for_every_k() {
    let mut rng = SplitMix64::new(31);
    for _ in 0..200 {
        let len = 1 + rng.index(40);
        let items = rng.vec(len, -20, 20); // narrow range: many duplicates
        let sorted = merge_sort(&items);
        for k in 1..=len {
            assert_eq!(quickselect(&items, k), Ok(sorted[k - 1]), "{items:?} k={k}");
        }
        assert!(quickselect(&items, 0).is_err());
        assert!(quickselect(&items, len + 1).is_err());
    }
}

#[test]
fn more_inversion_merge_sort_agrees_with_sorting_lessons() {
    let mut rng = SplitMix64::new(32);
    for _ in 0..200 {
        let len = rng.index(60);
        let items = rng.vec(len, -50, 50);
        let result = merge_sort_count_inversions(&items);
        assert_eq!(result.sorted, merge_sort(&items));
        assert_eq!(result.sorted, quick_sort(&items));
        let pairs = (0..items.len())
            .flat_map(|i| (i + 1..items.len()).map(move |j| (i, j)))
            .filter(|&(i, j)| items[i] > items[j])
            .count() as u64;
        assert_eq!(result.inversions, pairs, "{items:?}");
    }
}
