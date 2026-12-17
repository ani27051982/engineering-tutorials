//! Dynamic programming + shortest paths: the fewest coins for an amount is
//! the shortest path from 0 to that amount in the "amount graph".
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::dynamicprogramming::coinchange::coin_change;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;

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
        let mut edges = Vec::new();
        for x in 0..=target {
            for &c in &coins {
                if x + c <= target {
                    edges.push((x, x + c));
                }
            }
        }
        let shortest = dijkstra(target + 1, &edges, true, 0).unwrap()[target].map(|d| d as usize);
        assert_eq!(
            coin_change(&coins, target),
            shortest,
            "coins {coins:?} target {target}"
        );
    }
}
