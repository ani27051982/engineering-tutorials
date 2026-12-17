//! The phase-2 DP lessons (LIS, edit distance, matrix chain) and a few
//! other O(n log n) / O(n) lessons checked against slow, obviously correct
//! brute force on small seeded random inputs. LIS's brute force enumerates
//! subsequences with the bitmask subsets lesson.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::bitmanipulation::bitmasksubsets::bitmask_subsets;
use dsa::algorithms::divideandconquer::closestpair::closest_pair;
use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;
use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::{lis_length, lis_sequence};
use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;
use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;
use dsa::algorithms::twopointers::threesum::three_sum;

/// Edit distance by plain recursion over the three edits.
fn edit_distance_brute(a: &[u8], b: &[u8]) -> usize {
    match (a.split_first(), b.split_first()) {
        (None, _) => b.len(),
        (_, None) => a.len(),
        (Some((x, ra)), Some((y, rb))) if x == y => edit_distance_brute(ra, rb),
        (Some((_, ra)), Some((_, rb))) => {
            1 + edit_distance_brute(ra, b)
                .min(edit_distance_brute(a, rb))
                .min(edit_distance_brute(ra, rb))
        }
    }
}

/// Cheapest cost of multiplying matrices i..=j (1-based) by trying every split.
fn matrix_chain_brute(dims: &[u64], i: usize, j: usize) -> u64 {
    (i..j)
        .map(|k| {
            matrix_chain_brute(dims, i, k)
                + matrix_chain_brute(dims, k + 1, j)
                + dims[i - 1] * dims[k] * dims[j]
        })
        .min()
        .unwrap_or(0)
}

#[test]
fn more_lis_matches_subsequence_enumeration() {
    let mut rng = SplitMix64::new(101);
    for _ in 0..150 {
        let len = rng.index(12);
        let nums = rng.vec(len, -5, 5);
        // Every subsequence is a subset of positions kept in order.
        let longest = bitmask_subsets(&nums)
            .unwrap()
            .into_iter()
            .filter(|s| s.windows(2).all(|w| w[0] < w[1]))
            .map(|s| s.len())
            .max()
            .unwrap_or(0);
        assert_eq!(lis_length(&nums), longest, "{nums:?}");
        let sequence = lis_sequence(&nums);
        assert_eq!(sequence.len(), longest, "{nums:?}");
        assert!(sequence.windows(2).all(|w| w[0] < w[1]));
    }
}

#[test]
fn more_edit_distance_matches_recursion() {
    let mut rng = SplitMix64::new(102);
    for _ in 0..200 {
        let a: String = (0..rng.index(7))
            .map(|_| char::from(b"abc"[rng.index(3)]))
            .collect();
        let b: String = (0..rng.index(7))
            .map(|_| char::from(b"abc"[rng.index(3)]))
            .collect();
        assert_eq!(
            edit_distance(&a, &b),
            edit_distance_brute(a.as_bytes(), b.as_bytes()),
            "{a:?} vs {b:?}"
        );
    }
}

#[test]
fn more_matrix_chain_matches_trying_every_split() {
    let mut rng = SplitMix64::new(103);
    for _ in 0..100 {
        let dims: Vec<i64> = (0..2 + rng.index(7)).map(|_| rng.range(1, 30)).collect();
        let unsigned: Vec<u64> = dims.iter().map(|&d| d as u64).collect();
        let n = dims.len() - 1;
        assert_eq!(
            matrix_chain(&dims).unwrap().cost,
            matrix_chain_brute(&unsigned, 1, n),
            "{dims:?}"
        );
    }
}

#[test]
fn more_three_sum_matches_triple_loop() {
    let mut rng = SplitMix64::new(104);
    for _ in 0..200 {
        let len = rng.index(12);
        let nums = rng.vec(len, -6, 6);
        let target = rng.range(-4, 4);
        let mut expected = Vec::new();
        for i in 0..nums.len() {
            for j in i + 1..nums.len() {
                for k in j + 1..nums.len() {
                    if nums[i] + nums[j] + nums[k] == target {
                        let mut t = [nums[i], nums[j], nums[k]];
                        t.sort();
                        expected.push(t);
                    }
                }
            }
        }
        expected.sort();
        expected.dedup();
        assert_eq!(
            three_sum(&nums, target),
            expected,
            "{nums:?} target {target}"
        );
    }
}

#[test]
fn more_sliding_window_and_closest_pair_match_brute_force() {
    let mut rng = SplitMix64::new(105);
    for _ in 0..200 {
        let len = 1 + rng.index(15);
        let nums = rng.vec(len, -10, 10);
        let k = 1 + rng.index(nums.len());
        let best = nums
            .windows(k)
            .map(|w| w.iter().sum::<i64>())
            .max()
            .unwrap();
        assert_eq!(max_sum_subarray(&nums, k), Ok(i128::from(best)));

        let points: Vec<(i64, i64)> = (0..2 + rng.index(30))
            .map(|_| (rng.range(-20, 20), rng.range(-20, 20)))
            .collect();
        let closest = (0..points.len())
            .flat_map(|i| (i + 1..points.len()).map(move |j| (i, j)))
            .map(|(i, j)| {
                let (dx, dy) = (points[i].0 - points[j].0, points[i].1 - points[j].1);
                i128::from(dx * dx + dy * dy)
            })
            .min()
            .unwrap();
        assert_eq!(closest_pair(&points), Ok(closest), "{points:?}");
    }
}
