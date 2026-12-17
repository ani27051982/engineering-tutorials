//! Graph traversal + shortest paths + queue: BFS, DFS and Dijkstra must
//! agree on which vertices are reachable, and BFS must work on the tutorial
//! queue even when it has to grow many times.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::graphtraversal::bfs::bfs;
use dsa::algorithms::graphtraversal::dfs::dfs;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use std::collections::BTreeSet;

/// A random sparse graph: `(n, weighted edges)`.
fn random_graph(rng: &mut SplitMix64) -> (usize, Vec<(usize, usize, u64)>) {
    let n = 1 + rng.index(25);
    // Sparse on purpose, so that some vertices are unreachable.
    let edges = (0..rng.index(n * 2))
        .map(|_| (rng.index(n), rng.index(n), rng.range(0, 9) as u64))
        .collect();
    (n, edges)
}

#[test]
fn bfs_dfs_and_dijkstra_reach_the_same_vertices() {
    let mut rng = SplitMix64::new(5);
    for round in 0..120 {
        let directed = round % 2 == 0;
        let (n, edges) = random_graph(&mut rng);
        let source = rng.index(n);

        let bfs_order = bfs(n, &edges, directed, source).unwrap();
        let dfs_order = dfs(n, &edges, directed, source).unwrap();
        let bfs_set: BTreeSet<usize> = bfs_order.iter().copied().collect();
        let dfs_set: BTreeSet<usize> = dfs_order.iter().copied().collect();
        let reached_by_dijkstra: BTreeSet<usize> = dijkstra(n, &edges, directed, source)
            .unwrap()
            .iter()
            .enumerate()
            .filter_map(|(v, d)| d.map(|_| v))
            .collect();

        assert_eq!(bfs_set, dfs_set, "round {round}");
        assert_eq!(bfs_set, reached_by_dijkstra, "round {round}");
        assert!(bfs_set.contains(&source));
        // Each traversal lists every reachable vertex exactly once.
        assert_eq!(bfs_order.len(), bfs_set.len());
        assert_eq!(dfs_order.len(), dfs_set.len());
    }
}

#[test]
fn bfs_on_a_wide_star_grows_the_tutorial_queue() {
    // 1,000 leaves are enqueued before any is dequeued, so the circular
    // buffer behind BFS must grow (4 -> 8 -> ... -> 1024) and keep order.
    let star: Vec<(usize, usize)> = (1..=1_000).map(|leaf| (0, leaf)).collect();
    assert_eq!(
        bfs(1_001, &star, false, 0).unwrap(),
        (0..=1_000).collect::<Vec<_>>()
    );
}
