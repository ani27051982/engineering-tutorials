//! Searching: jump, interpolation and exponential search must give exactly
//! what binary search gives (leftmost index or `None`) on seeded random
//! sorted inputs produced by the sorting lessons; ternary search must find
//! the same peak as a linear scan.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::searching::binarysearch::binary_search;
use dsa::algorithms::searching::exponentialsearch::exponential_search;
use dsa::algorithms::searching::interpolationsearch::interpolation_search;
use dsa::algorithms::searching::jumpsearch::jump_search;
use dsa::algorithms::searching::linearsearch::linear_search;
use dsa::algorithms::searching::ternarysearch::ternary_search;
use dsa::algorithms::sorting::radixsort::radix_sort;
use dsa::algorithms::sorting::timsort::tim_sort;

#[test]
fn every_sorted_search_agrees_with_binary_search() {
    let mut rng = SplitMix64::new(31);
    for round in 0..150 {
        let len = rng.index(120);
        // Narrow ranges make duplicates; wide ones make skewed gaps.
        let spread = [5, 50, 1_000_000_000][round % 3];
        let sorted = if round % 2 == 0 {
            tim_sort(&rng.vec(len, -spread, spread))
        } else {
            radix_sort(&rng.vec(len, -spread, spread))
        };
        let mut targets: Vec<i64> = sorted.clone();
        targets.extend(rng.vec(10, -spread - 2, spread + 2));
        for target in targets {
            let expected = binary_search(&sorted, &target);
            // Leftmost: the same as the first match of a linear scan.
            assert_eq!(expected, linear_search(&sorted, &target));
            assert_eq!(
                jump_search(&sorted, &target),
                expected,
                "jump, round {round}"
            );
            assert_eq!(
                interpolation_search(&sorted, target),
                expected,
                "interpolation, round {round}"
            );
            assert_eq!(
                exponential_search(&sorted, &target),
                expected,
                "exponential, round {round}"
            );
        }
    }
}

#[test]
fn ternary_search_finds_the_peak_of_random_unimodal_lists() {
    let mut rng = SplitMix64::new(8);
    for round in 0..200 {
        // Strictly increasing then strictly decreasing: sort distinct
        // values and split them around the peak.
        let len = 1 + rng.index(80);
        let mut values: Vec<i64> = (0..len as i64).map(|i| i * 3 + rng.range(0, 2)).collect();
        values.dedup();
        let peak_at = rng.index(values.len());
        let peak = *values.last().unwrap();
        let mut rising: Vec<i64> = values[..values.len() - 1]
            .iter()
            .step_by(2)
            .copied()
            .collect();
        let mut falling: Vec<i64> = values[..values.len() - 1]
            .iter()
            .skip(1)
            .step_by(2)
            .copied()
            .collect();
        falling.reverse();
        rising.truncate(peak_at.min(rising.len()));
        let mut list = rising;
        list.push(peak);
        list.extend(falling);
        let expected = list.iter().position(|&x| x == peak).unwrap();
        assert_eq!(
            ternary_search(&list),
            Ok(expected),
            "round {round}: {list:?}"
        );
    }
}
