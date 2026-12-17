//! `algorithms/dynamicprogramming.json`: Fibonacci (both styles), coin
//! change (`-1` = impossible), LCS length and 0/1 knapsack.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, list, load, text, u64s, usizes};
use dsa::algorithms::dynamicprogramming::coinchange::coin_change;
use dsa::algorithms::dynamicprogramming::fibonacci::{fibonacci_bottom_up, fibonacci_memo};
use dsa::algorithms::dynamicprogramming::knapsack::knapsack;
use dsa::algorithms::dynamicprogramming::longestcommonsubsequence::lcs;

#[test]
fn fibonacci_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    for case in list(&fixture, "fibonacci") {
        let n = int(field(case, "n")) as u32;
        let expected = field(case, "expected").as_u64().expect("fib fits in u64");
        assert_eq!(fibonacci_memo(n), Some(expected), "fibonacci_memo({n})");
        assert_eq!(
            fibonacci_bottom_up(n),
            Some(expected),
            "fibonacci_bottom_up({n})"
        );
    }
}

#[test]
fn coin_change_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    for case in list(&fixture, "coin_change") {
        let coins = usizes(field(case, "coins"));
        let amount = int(field(case, "amount")) as usize;
        let got = coin_change(&coins, amount).map_or(-1, |n| n as i64);
        assert_eq!(
            got,
            int(field(case, "expected")),
            "coin_change({coins:?}, {amount})"
        );
    }
}

#[test]
fn lcs_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    for case in list(&fixture, "lcs") {
        let (a, b) = (text(field(case, "a")), text(field(case, "b")));
        assert_eq!(
            lcs(a, b) as i64,
            int(field(case, "expected")),
            "lcs({a:?}, {b:?})"
        );
    }
}

#[test]
fn knapsack_fixture() {
    let fixture = load("algorithms/dynamicprogramming.json");
    for case in list(&fixture, "knapsack") {
        let weights = usizes(field(case, "weights"));
        let values = u64s(field(case, "values"));
        let capacity = int(field(case, "capacity")) as usize;
        let expected = int(field(case, "expected")) as u64;
        assert_eq!(
            knapsack(&weights, &values, capacity),
            Ok(expected),
            "knapsack {weights:?}"
        );
    }
}
