//! Dynamic programming cross-checked against brute force (and against the
//! graph module) on small seeded random inputs.

use crate::support::SplitMix64;
use dsa::algorithms::dynamicprogramming::{coin_change, knapsack};
use dsa::algorithms::graph::Graph;

/// Fewest coins by trying every count of every coin. Exponential, so only
/// usable on tiny inputs, which is exactly what makes it a trustworthy oracle.
fn coin_change_brute_force(coins: &[usize], amount: usize) -> Option<usize> {
    fn search(coins: &[usize], remaining: usize) -> Option<usize> {
        let Some((&coin, rest)) = coins.split_first() else {
            return (remaining == 0).then_some(0);
        };
        (0..=remaining / coin)
            .filter_map(|count| search(rest, remaining - count * coin).map(|n| n + count))
            .min()
    }
    search(coins, amount)
}

/// Best knapsack value by trying all 2^n subsets.
fn knapsack_brute_force(weights: &[usize], values: &[u64], capacity: usize) -> u64 {
    (0u32..1 << weights.len())
        .filter_map(|mask| {
            let chosen = (0..weights.len()).filter(|i| mask & (1 << i) != 0);
            let (w, v) = chosen.fold((0, 0), |(w, v), i| (w + weights[i], v + values[i]));
            (w <= capacity).then_some(v)
        })
        .max()
        .unwrap_or(0)
}

#[test]
fn coin_change_matches_brute_force() {
    let mut rng = SplitMix64::new(42);
    for _ in 0..200 {
        let coins: Vec<usize> = (0..1 + rng.index(3))
            .map(|_| rng.range(1, 9) as usize)
            .collect();
        let amount = rng.index(25);
        assert_eq!(
            coin_change(&coins, amount),
            coin_change_brute_force(&coins, amount),
            "coins {coins:?} amount {amount}"
        );
    }
}

#[test]
fn coin_change_equals_shortest_path_in_the_amount_graph() {
    // Vertices are amounts 0..=target; each coin c is an edge x -> x + c of
    // weight 1. The fewest coins is then the shortest path from 0 to target.
    let mut rng = SplitMix64::new(43);
    for _ in 0..60 {
        let coins: Vec<usize> = (0..1 + rng.index(4))
            .map(|_| rng.range(1, 12) as usize)
            .collect();
        let target = rng.index(60);
        let mut graph = Graph::new(target + 1, true);
        for x in 0..=target {
            for &c in &coins {
                if x + c <= target {
                    graph.add_edge(x, x + c).unwrap();
                }
            }
        }
        let shortest = graph.dijkstra(0).unwrap()[target].map(|d| d as usize);
        assert_eq!(
            coin_change(&coins, target),
            shortest,
            "coins {coins:?} target {target}"
        );
    }
}

#[test]
fn knapsack_matches_brute_force() {
    let mut rng = SplitMix64::new(44);
    for _ in 0..200 {
        let n = rng.index(9);
        let weights: Vec<usize> = (0..n).map(|_| rng.range(1, 10) as usize).collect();
        let values: Vec<u64> = (0..n).map(|_| rng.range(0, 30) as u64).collect();
        let capacity = rng.index(30);
        assert_eq!(
            knapsack(&weights, &values, capacity),
            Ok(knapsack_brute_force(&weights, &values, capacity)),
            "w {weights:?} v {values:?} cap {capacity}"
        );
    }
}
