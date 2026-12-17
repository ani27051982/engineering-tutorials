//! Graph ordering + queue: Kahn's topological sort (which runs on the
//! tutorial queue) respects every edge of random DAGs.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;

#[test]
fn topological_order_respects_random_dag_edges() {
    let mut rng = SplitMix64::new(77);
    for _ in 0..50 {
        let n = 1 + rng.index(20);
        let mut edges = Vec::new();
        for _ in 0..rng.index(n * 3) {
            let (a, b) = (rng.index(n), rng.index(n));
            // Only "low -> high" edges, so the graph cannot have a cycle.
            if a < b {
                edges.push((a, b));
            }
        }
        let order = topological_sort_kahn(n, &edges).unwrap();
        assert_eq!(order.len(), n);
        let mut position = vec![0; n];
        for (i, &v) in order.iter().enumerate() {
            position[v] = i;
        }
        for (a, b) in edges {
            assert!(position[a] < position[b]);
        }
    }
}

#[test]
fn adding_a_back_edge_makes_the_order_empty() {
    let mut rng = SplitMix64::new(78);
    for _ in 0..30 {
        let n = 2 + rng.index(15);
        // A path 0 -> 1 -> ... -> n-1, then one edge back closes a cycle.
        let mut edges: Vec<(usize, usize)> = (1..n).map(|v| (v - 1, v)).collect();
        assert_eq!(topological_sort_kahn(n, &edges).unwrap().len(), n);
        let from = 1 + rng.index(n - 1);
        let to = rng.index(from);
        edges.push((from, to));
        assert_eq!(topological_sort_kahn(n, &edges), Ok(vec![]));
    }
}
