//! # Timsort (simplified)
//!
//! The hybrid behind Python's `sorted` and Java's object sort. Real data is
//! rarely random: it is full of already ordered stretches ("runs").
//! Timsort finds those natural runs, makes short ones at least
//! [`MIN_RUN`] long with binary insertion sort, and merges the runs with a
//! stack whose length invariants keep the merges balanced. O(n log n)
//! worst case, O(n) on sorted input, O(n) extra space, stable.
//!
//! Simplified compared with CPython: `MIN_RUN` is fixed at 32 and there is
//! no galloping mode. The run-stack rules are the corrected ones (the
//! original 2002 rule missed a case, found by formal verification in 2015).
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;

/// Runs shorter than this (except the last piece of the input) are
/// extended to this length with binary insertion sort.
pub const MIN_RUN: usize = 32;

/// Timsort: returns a new sorted `Vec`; the input is not modified.
///
/// O(n log n) worst case, O(n) on input that is already sorted or sorted
/// in reverse (one run, no merge), O(n) extra space. Stable.
///
/// ```
/// use dsa::algorithms::sorting::timsort::tim_sort;
/// let input: Vec<i32> = (0..50).chain((0..50).rev()).collect();
/// let mut expected = input.clone();
/// expected.sort();
/// assert_eq!(tim_sort(&input), expected);
/// ```
pub fn tim_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    tim_sort_by(input, T::cmp)
}

/// Timsort by a key, like `slice::sort_by_key`: only keys are compared, so
/// records with equal keys keep their input order. O(n log n).
///
/// ```
/// use dsa::algorithms::sorting::timsort::tim_sort_by_key;
/// let records = [(5, "a"), (5, "b"), (4, "c")];
/// assert_eq!(tim_sort_by_key(&records, |r| r.0), vec![(4, "c"), (5, "a"), (5, "b")]);
/// ```
pub fn tim_sort_by_key<T: Clone, K: Ord>(input: &[T], key: impl Fn(&T) -> K) -> Vec<T> {
    tim_sort_by(input, |a, b| key(a).cmp(&key(b)))
}

/// Timsort with a custom comparison, like `slice::sort_by`. Stable.
///
/// 1. From the current position find a natural run: non-descending
///    (`a[i] <= a[i+1]`) or **strictly** descending; a strictly descending
///    run is reversed in place. (Reversing a run with equal keys would swap
///    them, which is why the descending test is strict.)
/// 2. If the run is shorter than `min(MIN_RUN, remaining)`, extend it with
///    binary insertion sort (insertion point = after equal keys).
/// 3. Push the run and merge while the stack invariants fail (see
///    `collapse`); at the end merge everything.
///
/// O(n log n) worst case, O(n) on sorted input, O(n) extra space.
pub fn tim_sort_by<T: Clone>(input: &[T], compare: impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    let mut items = input.to_vec();
    let n = items.len();
    // Each run is (start, length); runs are adjacent and in order.
    let mut runs: Vec<(usize, usize)> = Vec::new();
    let mut start = 0;
    while start < n {
        let mut length = natural_run(&mut items[start..], &compare);
        let wanted = MIN_RUN.min(n - start);
        if length < wanted {
            binary_insertion_sort(&mut items[start..start + wanted], length, &compare);
            length = wanted;
        }
        runs.push((start, length));
        collapse(&mut items, &mut runs, &compare);
        start += length;
    }
    // Merge what is left, always merging the middle run with its smaller
    // neighbour so the merges stay balanced.
    while runs.len() > 1 {
        let k = runs.len();
        if k >= 3 && runs[k - 3].1 < runs[k - 1].1 {
            merge_at(&mut items, &mut runs, k - 3, &compare);
        } else {
            merge_at(&mut items, &mut runs, k - 2, &compare);
        }
    }
    items
}

/// Length of the run at the start of `items`; reverses it in place if it is
/// strictly descending, so every run returned is non-descending. O(run).
fn natural_run<T>(items: &mut [T], compare: &impl Fn(&T, &T) -> Ordering) -> usize {
    if items.len() < 2 {
        return items.len();
    }
    let less = |a: &T, b: &T| compare(a, b) == Ordering::Less;
    let mut end = 2;
    if less(&items[1], &items[0]) {
        // Strictly descending: a[i] < a[i-1] all the way.
        while end < items.len() && less(&items[end], &items[end - 1]) {
            end += 1;
        }
        items[..end].reverse();
    } else {
        // Non-descending: a[i] >= a[i-1] all the way.
        while end < items.len() && !less(&items[end], &items[end - 1]) {
            end += 1;
        }
    }
    end
}

/// Insertion sort of `items`, whose first `sorted` elements are already in
/// order. The insertion point is found by binary search and is the UPPER
/// bound (after equal keys), which keeps the sort stable. O(k²) moves,
/// O(k log k) comparisons for `k = items.len()`.
fn binary_insertion_sort<T>(items: &mut [T], sorted: usize, compare: &impl Fn(&T, &T) -> Ordering) {
    for i in sorted.max(1)..items.len() {
        // First position in items[..i] whose element is greater than items[i].
        let (mut lo, mut hi) = (0, i);
        while lo < hi {
            let mid = lo + (hi - lo) / 2;
            if compare(&items[i], &items[mid]) == Ordering::Less {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        // Move items[i] to position lo, shifting items[lo..i] right by one.
        items[lo..=i].rotate_right(1);
    }
}

/// Merges runs at the top of the stack while the invariants fail. With run
/// lengths `..., W, Z, Y, X` (X on top), the invariants are `Z > Y + X`,
/// `W > Z + Y` and `Y > X`; together they make the lengths grow at least
/// like Fibonacci numbers, so the stack stays O(log n) deep and merges pair
/// runs of similar size.
fn collapse<T: Clone>(
    items: &mut [T],
    runs: &mut Vec<(usize, usize)>,
    compare: &impl Fn(&T, &T) -> Ordering,
) {
    loop {
        let k = runs.len();
        let len = |i: usize| runs[i].1;
        if k >= 3
            && (len(k - 3) <= len(k - 2) + len(k - 1)
                || (k >= 4 && len(k - 4) <= len(k - 3) + len(k - 2)))
        {
            // Merge Y with the smaller of its neighbours Z and X.
            if len(k - 3) < len(k - 1) {
                merge_at(items, runs, k - 3, compare);
            } else {
                merge_at(items, runs, k - 2, compare);
            }
        } else if k >= 2 && len(k - 2) <= len(k - 1) {
            merge_at(items, runs, k - 2, compare);
        } else {
            break;
        }
    }
}

/// Merges run `i` with run `i + 1` (adjacent in `items`) and replaces both
/// with one run on the stack. Stable: on ties the LEFT run's element goes
/// first. O(length of both runs) time, O(left run) extra space.
fn merge_at<T: Clone>(
    items: &mut [T],
    runs: &mut Vec<(usize, usize)>,
    i: usize,
    compare: &impl Fn(&T, &T) -> Ordering,
) {
    let (start, left_len) = runs[i];
    let right_len = runs[i + 1].1;
    let mid = start + left_len;
    let end = mid + right_len;
    // Copy the left run out; the merged output is written from `start`, and
    // the write position never overtakes the unread part of the right run.
    let left: Vec<T> = items[start..mid].to_vec();
    let (mut l, mut r, mut out) = (0, mid, start);
    while l < left.len() && r < end {
        if compare(&items[r], &left[l]) == Ordering::Less {
            items[out] = items[r].clone();
            r += 1;
        } else {
            items[out] = left[l].clone();
            l += 1;
        }
        out += 1;
    }
    // Leftover right elements are already in place; copy leftover left ones.
    for value in &left[l..] {
        items[out] = value.clone();
        out += 1;
    }
    runs[i] = (start, left_len + right_len);
    runs.remove(i + 1);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::{check_sorts_i64, stability_case};

    /// Deterministic pseudo-random numbers (an LCG) for the larger tests.
    fn pseudo_random(len: usize, seed: u64) -> Vec<i64> {
        let mut state = seed;
        (0..len)
            .map(|_| {
                state = state
                    .wrapping_mul(6_364_136_223_846_793_005)
                    .wrapping_add(1);
                ((state >> 33) % 1000) as i64 - 500
            })
            .collect()
    }

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("tim_sort", tim_sort);
    }

    #[test]
    fn is_stable() {
        let (input, expected) = stability_case();
        assert_eq!(tim_sort(&input), expected);
    }

    #[test]
    fn does_not_reverse_runs_with_equal_keys() {
        // Bug guarded: treating a[i] >= a[i+1] as "descending" reverses
        // (5, a), (5, b) and breaks stability.
        let records = [(5, 'a'), (5, 'b'), (4, 'c'), (4, 'd'), (3, 'e')];
        assert_eq!(
            tim_sort_by_key(&records, |r| r.0),
            vec![(3, 'e'), (4, 'c'), (4, 'd'), (5, 'a'), (5, 'b')]
        );
    }

    #[test]
    fn natural_run_detection() {
        let mut ascending = [1, 2, 2, 3, 1];
        assert_eq!(natural_run(&mut ascending, &i32::cmp), 4);
        let mut descending = [5, 4, 2, 2];
        assert_eq!(natural_run(&mut descending, &i32::cmp), 3);
        assert_eq!(descending, [2, 4, 5, 2]);
        assert_eq!(natural_run::<i32>(&mut [], &i32::cmp), 0);
    }

    #[test]
    fn binary_insertion_inserts_after_equal_keys() {
        let mut records = [(1, 'a'), (3, 'b'), (1, 'c')];
        binary_insertion_sort(&mut records, 2, &|x: &(i32, char), y: &(i32, char)| {
            x.0.cmp(&y.0)
        });
        assert_eq!(records, [(1, 'a'), (1, 'c'), (3, 'b')]);
    }

    #[test]
    fn matches_std_sort_on_inputs_that_need_many_merges() {
        for (len, seed) in [(33, 1), (64, 2), (100, 3), (1000, 4), (5000, 5)] {
            let input = pseudo_random(len, seed);
            let mut expected = input.clone();
            expected.sort();
            assert_eq!(tim_sort(&input), expected, "len {len}");
        }
    }

    #[test]
    fn stable_on_many_records() {
        let keys = pseudo_random(2000, 9);
        let records: Vec<(i64, usize)> = keys.iter().map(|&k| k % 7).zip(0..).collect();
        let mut expected = records.clone();
        expected.sort_by_key(|r| r.0); // std's sort is stable
        assert_eq!(tim_sort_by_key(&records, |r| r.0), expected);
    }

    #[test]
    fn organ_pipe_and_reversed_inputs() {
        let organ: Vec<i32> = (0..40).chain((0..40).rev()).collect();
        let mut expected = organ.clone();
        expected.sort();
        assert_eq!(tim_sort(&organ), expected);
        let reversed: Vec<i32> = (0..300).rev().collect();
        assert_eq!(tim_sort(&reversed), (0..300).collect::<Vec<_>>());
    }
}
