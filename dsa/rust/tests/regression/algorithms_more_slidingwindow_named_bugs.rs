//! Named regressions for the sliding window lessons. Each test name states
//! the bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::slidingwindow::longestsubstringwithoutrepeats::longest_substring_without_repeats;
use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;
use dsa::algorithms::slidingwindow::minimumwindowsubstring::minimum_window_substring;

#[test]
fn max_sum_subarray_starts_from_the_first_window_not_zero() {
    // Bug: best = 0 initially reports 0 when every window is negative.
    assert_eq!(max_sum_subarray(&[-8, -7, -9], 1), Ok(-7));
}

#[test]
fn max_sum_subarray_includes_the_last_window() {
    // Bug: looping `right < n - 1` never looks at the final window [9, 9].
    assert_eq!(max_sum_subarray(&[1, 1, 1, 9, 9], 2), Ok(18));
}

#[test]
fn longest_substring_start_never_moves_backwards() {
    // Bug: jumping to last['a'] + 1 = 1 at the final 'a' of "abba" moves
    // start back before the second 'b' and reports "bba".
    assert_eq!(longest_substring_without_repeats("abba"), "ab");
}

#[test]
fn longest_substring_keeps_the_leftmost_on_ties() {
    // Bug: `>=` on ties returns the later window "kew".
    assert_eq!(longest_substring_without_repeats("pwwkew"), "wke");
}

#[test]
fn minimum_window_counts_multiplicity_and_case() {
    // Bugs: a set instead of counts accepts "a" for "aa"; case folding
    // treats 'A' as 'a' and returns "Ab" instead of "aAb".
    assert_eq!(minimum_window_substring("a", "aa"), "");
    assert_eq!(minimum_window_substring("aAbB", "ab"), "aAb");
}
