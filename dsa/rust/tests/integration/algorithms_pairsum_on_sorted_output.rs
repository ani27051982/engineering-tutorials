//! Two pointers + sorting: `pair_sum` on merge sort's output finds a valid
//! pair whenever a brute-force search says one exists.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::algorithms::twopointers::pairsum::pair_sum;

#[test]
fn pair_sum_on_sorted_output_finds_a_valid_pair_whenever_one_exists() {
    let mut rng = SplitMix64::new(9);
    for _ in 0..100 {
        let len = rng.index(30);
        let sorted = merge_sort(&rng.vec(len, -20, 20));
        let target = rng.range(-40, 40);
        let exists = (0..sorted.len())
            .any(|i| (i + 1..sorted.len()).any(|j| sorted[i] + sorted[j] == target));
        match pair_sum(&sorted, target) {
            Some((i, j)) => {
                assert!(i < j);
                assert_eq!(sorted[i] + sorted[j], target);
            }
            None => assert!(!exists, "missed a pair for {target} in {sorted:?}"),
        }
    }
}
