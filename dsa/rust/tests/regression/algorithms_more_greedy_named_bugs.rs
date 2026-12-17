//! Named regressions for the greedy lessons. Each test name states the bug
//! it guards against; the comment says how the buggy version would fail.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::greedy::activityselection::activity_selection;
use dsa::algorithms::greedy::fractionalknapsack::fractional_knapsack;
use dsa::algorithms::greedy::huffmancoding::huffman_codes;
use dsa::algorithms::greedy::jobsequencing::job_sequencing;

#[test]
fn activity_selection_sorts_by_finish_not_start() {
    // Bug: sorting by start picks the long [0, 10] first and gets 1
    // activity instead of 3.
    assert_eq!(
        activity_selection(&[(0, 10), (1, 2), (3, 4), (5, 6)]),
        Ok(vec![1, 2, 3])
    );
}

#[test]
fn activity_selection_allows_touching_activities_and_returns_original_indices() {
    // Bugs: strict `>` rejects [2, 3] after [1, 2]; returning positions in
    // the sorted order would give [0, 1] here instead of [1, 0].
    assert_eq!(activity_selection(&[(2, 3), (1, 2)]), Ok(vec![1, 0]));
}

#[test]
fn fractional_knapsack_does_not_truncate_fractions() {
    // Bug: integer division takes 10 * 1 / 3 = 3 instead of 3.333...
    let best = fractional_knapsack(&[3], &[10], 1).unwrap();
    assert!((best - 10.0 / 3.0).abs() < 1e-9, "{best}");
}

#[test]
fn fractional_knapsack_orders_by_ratio_not_value() {
    // Bug: by value it takes the 9 (weight 3) and the 8 (2 of weight 4):
    // 13; by ratio 7/1, 9/3, then half of 8/4 = 18.
    let best = fractional_knapsack(&[4, 1, 3, 2], &[8, 7, 9, 1], 5).unwrap();
    assert!((best - 18.0).abs() < 1e-9, "{best}");
}

#[test]
fn huffman_breaks_frequency_ties_by_creation_number() {
    // Bug: a heap keyed by frequency alone may pop the merged a+b node
    // before the older leaf c, giving c = "1" instead of "0".
    let codes = huffman_codes(&[("a", 1), ("b", 1), ("c", 2)]).unwrap();
    let codes: Vec<&str> = codes.iter().map(|(_, code)| code.as_str()).collect();
    assert_eq!(codes, ["10", "11", "0"]);
}

#[test]
fn huffman_single_symbol_gets_a_one_bit_code() {
    // Bug: the root is a leaf, so the walk produces the empty code "".
    let codes = huffman_codes(&[("x", 7)]).unwrap();
    assert_eq!(codes[0].1, "0");
}

#[test]
fn job_sequencing_uses_the_latest_free_slot() {
    // Bug: the earliest free slot puts "a" (deadline 4) in slot 1, which
    // blocks "c" (deadline 1, profit 40): profit 20 + 0 instead of 60.
    let plan = job_sequencing(&[("a", 4, 20), ("b", 1, 10), ("c", 1, 40), ("d", 1, 30)]).unwrap();
    assert_eq!(plan.profit, 60);
    assert_eq!(plan.schedule, ["c", "a"]);
}

#[test]
fn job_sequencing_slots_start_at_one() {
    // Bug: a 0-based slot array leaves deadline 1 with nowhere to go.
    let plan = job_sequencing(&[("only", 1, 5)]).unwrap();
    assert_eq!(plan.schedule, ["only"]);
}
