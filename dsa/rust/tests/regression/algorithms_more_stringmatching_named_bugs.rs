//! Named regressions for the string matching lessons. Each test name states
//! the bug it guards against.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::kmp::{kmp_search, prefix_function};
use dsa::algorithms::stringmatching::manacher::manacher;
use dsa::algorithms::stringmatching::naive::naive_search;
use dsa::algorithms::stringmatching::rabinkarp::rabin_karp_search;
use dsa::algorithms::stringmatching::zalgorithm::{z_array, z_search};

#[test]
fn naive_search_checks_the_last_alignment() {
    // Bug: `i < n - m` never tries the final position (pattern == text).
    assert_eq!(naive_search("same", "same"), Ok(vec![0]));
}

#[test]
fn kmp_keeps_the_border_after_a_match() {
    // Bug: resetting k to 0 after a match misses overlaps: [0, 2] only.
    assert_eq!(kmp_search("aaaaa", "aa"), Ok(vec![0, 1, 2, 3]));
    assert_eq!(kmp_search("aabaabaaab", "aabaa"), Ok(vec![0, 3]));
}

#[test]
fn prefix_function_starts_at_zero_not_minus_one() {
    // Bug: the pi[0] = -1 convention leaking out of the function.
    assert_eq!(prefix_function("abab"), vec![0, 0, 1, 2]);
}

#[test]
fn rabin_karp_verifies_hash_hits() {
    // Bug: trusting equal hashes reports [0, 6, 12]: "cavsow" and "wxuuev"
    // share a hash.
    assert_eq!(
        rabin_karp_search("cavsowwxuuevcavsow", "wxuuev"),
        Ok(vec![6])
    );
}

#[test]
fn rabin_karp_rolling_subtraction_stays_non_negative() {
    // Bug: a negative remainder after removing the leaving byte (in
    // languages whose % can be negative) breaks every later window hash.
    // High bytes leaving the window exercise the subtraction hardest.
    let text = "~~~~~~~~~~ab";
    assert_eq!(rabin_karp_search(text, "ab"), Ok(vec![10]));
}

#[test]
fn z_array_starts_with_the_length() {
    // Bug: the z[0] = 0 convention.
    assert_eq!(z_array("aaa"), vec![3, 2, 1]);
}

#[test]
fn z_search_needs_no_separator_that_could_occur_in_the_text() {
    // Bug: pattern + "$" + text finds a fake match when the text contains $.
    assert_eq!(z_search("a$b$", "b$"), Ok(vec![2]));
    assert_eq!(z_search("$$$", "$$"), Ok(vec![0, 1]));
}

#[test]
fn manacher_finds_even_length_palindromes() {
    // Bug: odd centres only return "c" for "cbbd".
    assert_eq!(manacher("cbbd"), "bb");
}

#[test]
fn manacher_returns_the_leftmost_on_ties() {
    // Bug: `>=` on equal length returns "aba" for "babad".
    assert_eq!(manacher("babad"), "bab");
}
