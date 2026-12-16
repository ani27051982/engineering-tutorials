//! Shared fixtures for the five algorithm topics.

use crate::fixtures::{field, index_or_minus_one, ints, list, load, usizes};
use dsa::algorithms::dynamicprogramming::{
    coin_change, fibonacci_bottom_up, fibonacci_memo, knapsack, lcs,
};
use dsa::algorithms::graph::Graph;
use dsa::algorithms::searching::{binary_search, lower_bound};
use dsa::algorithms::sorting::{counting_sort, heap_sort, insertion_sort, merge_sort, quick_sort};
use dsa::algorithms::twopointers::{is_palindrome, max_area, pair_sum, remove_duplicates};
use serde_json::Value;

fn int(value: &Value) -> i64 {
    value
        .as_i64()
        .unwrap_or_else(|| panic!("expected an integer, got {value}"))
}

fn text(value: &Value) -> &str {
    value
        .as_str()
        .unwrap_or_else(|| panic!("expected a string, got {value}"))
}

#[test]
fn sorting_fixture() {
    let fixture = load("sorting");
    for case in list(&fixture, "cases") {
        let name = text(field(case, "name"));
        let input = ints(field(case, "input"));
        let expected = ints(field(case, "expected"));
        let snapshot = input.clone();
        assert_eq!(insertion_sort(&input), expected, "insertion_sort/{name}");
        assert_eq!(merge_sort(&input), expected, "merge_sort/{name}");
        assert_eq!(quick_sort(&input), expected, "quick_sort/{name}");
        assert_eq!(heap_sort(&input), expected, "heap_sort/{name}");
        assert_eq!(counting_sort(&input), Ok(expected), "counting_sort/{name}");
        assert_eq!(input, snapshot, "{name}: a sort mutated its input");
    }
}

#[test]
fn searching_fixture() {
    let fixture = load("searching");
    for case in list(&fixture, "cases") {
        let name = text(field(case, "name"));
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        assert_eq!(
            index_or_minus_one(binary_search(&array, &target)),
            *field(case, "binary_search"),
            "binary_search/{name}"
        );
        assert_eq!(
            lower_bound(&array, &target) as i64,
            int(field(case, "lower_bound")),
            "lower_bound/{name}"
        );
    }
}

/// Builds a graph from fixture edges `[u, v]` or `[u, v, weight]`.
fn graph_from(case: &Value, directed: bool) -> Graph {
    let n = int(field(case, "n")) as usize;
    let mut graph = Graph::new(n, directed);
    for edge in list(case, "edges") {
        let edge = usizes(edge);
        let weight = edge.get(2).map_or(1, |&w| w as u64);
        graph
            .add_weighted_edge(edge[0], edge[1], weight)
            .expect("fixture edges use valid vertices");
    }
    graph
}

#[test]
fn graph_fixture() {
    let fixture = load("graph");
    for case in list(&fixture, "traversal") {
        let name = text(field(case, "name"));
        let directed = field(case, "directed")
            .as_bool()
            .expect("directed is a bool");
        let graph = graph_from(case, directed);
        let source = int(field(case, "source")) as usize;
        assert_eq!(
            graph.bfs(source).unwrap(),
            usizes(field(case, "bfs")),
            "bfs/{name}"
        );
        assert_eq!(
            graph.dfs(source).unwrap(),
            usizes(field(case, "dfs")),
            "dfs/{name}"
        );
    }
    for case in list(&fixture, "shortest_path") {
        let name = text(field(case, "name"));
        let directed = field(case, "directed")
            .as_bool()
            .expect("directed is a bool");
        let graph = graph_from(case, directed);
        let source = int(field(case, "source")) as usize;
        // None (unreachable) is -1 in the fixture.
        let got: Vec<i64> = graph
            .dijkstra(source)
            .unwrap()
            .into_iter()
            .map(|d| d.map_or(-1, |d| d as i64))
            .collect();
        assert_eq!(got, ints(field(case, "distances")), "dijkstra/{name}");
    }
    for case in list(&fixture, "topological") {
        let name = text(field(case, "name"));
        let graph = graph_from(case, true);
        assert_eq!(
            graph.topological_sort(),
            usizes(field(case, "order")),
            "topological/{name}"
        );
    }
}

#[test]
fn dynamicprogramming_fixture() {
    let fixture = load("dynamicprogramming");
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
    for case in list(&fixture, "lcs") {
        let (a, b) = (text(field(case, "a")), text(field(case, "b")));
        assert_eq!(
            lcs(a, b) as i64,
            int(field(case, "expected")),
            "lcs({a:?}, {b:?})"
        );
    }
    for case in list(&fixture, "knapsack") {
        let weights = usizes(field(case, "weights"));
        let values: Vec<u64> = usizes(field(case, "values"))
            .into_iter()
            .map(|v| v as u64)
            .collect();
        let capacity = int(field(case, "capacity")) as usize;
        let expected = int(field(case, "expected")) as u64;
        assert_eq!(
            knapsack(&weights, &values, capacity),
            Ok(expected),
            "knapsack {weights:?}"
        );
    }
}

#[test]
fn twopointers_fixture() {
    let fixture = load("twopointers");
    for case in list(&fixture, "pair_sum") {
        let array = ints(field(case, "array"));
        let target = int(field(case, "target"));
        // The fixture writes a pair as [i, j] and "no pair" as [].
        let got: Vec<i64> =
            pair_sum(&array, target).map_or_else(Vec::new, |(i, j)| vec![i as i64, j as i64]);
        assert_eq!(
            got,
            ints(field(case, "expected")),
            "pair_sum({array:?}, {target})"
        );
    }
    for case in list(&fixture, "remove_duplicates") {
        let array = ints(field(case, "array"));
        assert_eq!(
            remove_duplicates(&array),
            ints(field(case, "expected")),
            "{array:?}"
        );
    }
    for case in list(&fixture, "is_palindrome") {
        let input = text(field(case, "text"));
        let expected = field(case, "expected").as_bool().expect("a bool");
        assert_eq!(is_palindrome(input), expected, "is_palindrome({input:?})");
    }
    for case in list(&fixture, "max_area") {
        let heights: Vec<u64> = usizes(field(case, "heights"))
            .into_iter()
            .map(|h| h as u64)
            .collect();
        assert_eq!(
            max_area(&heights) as i64,
            int(field(case, "expected")),
            "{heights:?}"
        );
    }
}
