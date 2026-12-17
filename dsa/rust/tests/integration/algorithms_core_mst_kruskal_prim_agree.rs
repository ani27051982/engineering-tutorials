//! Minimum spanning tree: Kruskal and Prim must give forests with the same
//! total weight and edge count (`n − components`, using the
//! connected-components lesson) on seeded random graphs, including
//! negative weights, self-loops and parallel edges.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::graphtraversal::connectedcomponents::connected_components;
use dsa::algorithms::minimumspanningtree::kruskal::kruskal;
use dsa::algorithms::minimumspanningtree::prim::prim;

#[test]
fn kruskal_and_prim_give_the_same_total() {
    let mut rng = SplitMix64::new(1234);
    for round in 0..200 {
        let n = rng.index(20);
        let edges: Vec<(usize, usize, i64)> = if n == 0 {
            Vec::new()
        } else {
            (0..rng.index(n * 3 + 1))
                .map(|_| (rng.index(n), rng.index(n), rng.range(-5, 15)))
                .collect()
        };
        let by_kruskal = kruskal(n, &edges).unwrap();
        let by_prim = prim(n, &edges).unwrap();
        let total = |tree: &[(usize, usize, i64)]| tree.iter().map(|e| e.2).sum::<i64>();
        assert_eq!(total(&by_kruskal), total(&by_prim), "round {round}");

        let components = connected_components(
            n,
            &edges.iter().map(|&(u, v, _)| (u, v)).collect::<Vec<_>>(),
        )
        .unwrap()
        .len();
        assert_eq!(by_kruskal.len(), n - components, "round {round}");
        assert_eq!(by_prim.len(), n - components, "round {round}");
        // Both forests use only input edges and never a self-loop.
        for &(u, v, w) in by_kruskal.iter().chain(&by_prim) {
            assert_ne!(u, v);
            assert!(edges
                .iter()
                .any(|&(a, b, c)| c == w && ((a, b) == (u, v) || (a, b) == (v, u))));
        }
    }
}
