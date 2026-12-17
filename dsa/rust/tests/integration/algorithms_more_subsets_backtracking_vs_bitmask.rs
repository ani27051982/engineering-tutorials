//! Backtracking subsets and bitmask subsets list the same 2ⁿ subsets (in
//! different orders), and every permutation from the backtracking lesson
//! is an arrangement of the full subset.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::backtracking::permutations::permutations;
use dsa::algorithms::backtracking::subsets::subsets;
use dsa::algorithms::bitmanipulation::bitmasksubsets::bitmask_subsets;
use dsa::algorithms::sorting::mergesort::merge_sort;

#[test]
fn more_backtracking_and_bitmask_subsets_are_the_same_multiset() {
    let mut rng = SplitMix64::new(11);
    for _ in 0..100 {
        let len = rng.index(9);
        let items = rng.vec(len, 0, 4); // duplicates on purpose
        let mut by_backtracking = subsets(&items);
        let mut by_bitmask = bitmask_subsets(&items).expect("at most 20 items");
        assert_eq!(by_backtracking.len(), 1 << items.len());
        by_backtracking.sort();
        by_bitmask.sort();
        assert_eq!(by_backtracking, by_bitmask, "{items:?}");
    }
}

#[test]
fn more_subsets_keep_input_order_inside_each_subset() {
    let items = [5, 3, 9, 1];
    let position = |x: &i64| items.iter().position(|y| y == x).unwrap();
    for subset in subsets(&items)
        .iter()
        .chain(&bitmask_subsets(&items).unwrap())
    {
        assert!(subset.windows(2).all(|w| position(&w[0]) < position(&w[1])));
    }
}

#[test]
fn more_permutations_are_arrangements_of_the_items() {
    let mut rng = SplitMix64::new(12);
    for _ in 0..30 {
        let len = rng.index(6);
        let items = rng.vec(len, -3, 3);
        let sorted_items = merge_sort(&items);
        let all = permutations(&items);
        let expected_count: usize = (1..=items.len()).product();
        assert_eq!(all.len(), expected_count);
        assert!(all.iter().all(|p| merge_sort(p) == sorted_items));
    }
}
