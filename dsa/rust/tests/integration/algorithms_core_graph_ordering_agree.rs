//! Graph ordering: Kosaraju and Tarjan must find the same strongly
//! connected components on random directed graphs; both topological sorts
//! must give valid orders on random DAGs and agree on whether a cycle
//! exists (also with `has_cycle` from graph traversal).
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::graphordering::kosaraju::kosaraju;
use dsa::algorithms::graphordering::tarjan::tarjan;
use dsa::algorithms::graphordering::topologicalsortdfs::topological_sort_dfs;
use dsa::algorithms::graphordering::topologicalsortkahn::topological_sort_kahn;
use dsa::algorithms::graphtraversal::cycledetection::has_cycle;

fn random_graph(rng: &mut SplitMix64) -> (usize, Vec<(usize, usize)>) {
    let n = 1 + rng.index(20);
    let edges = (0..rng.index(n * 2))
        .map(|_| (rng.index(n), rng.index(n)))
        .collect();
    (n, edges)
}

/// `true` if `order` lists every vertex once and puts each edge's tail
/// before its head.
fn is_topological(n: usize, edges: &[(usize, usize)], order: &[usize]) -> bool {
    let mut position = vec![usize::MAX; n];
    for (i, &v) in order.iter().enumerate() {
        position[v] = i;
    }
    order.len() == n
        && position.iter().all(|&p| p != usize::MAX)
        && edges.iter().all(|&(u, v)| position[u] < position[v])
}

#[test]
fn kosaraju_and_tarjan_find_the_same_components() {
    let mut rng = SplitMix64::new(606);
    for round in 0..300 {
        let (n, edges) = random_graph(&mut rng);
        let a = kosaraju(n, &edges).unwrap();
        assert_eq!(a, tarjan(n, &edges).unwrap(), "round {round}");
        // A partition of 0..n.
        let mut all: Vec<usize> = a.concat();
        all.sort_unstable();
        assert_eq!(all, (0..n).collect::<Vec<_>>());
    }
}

#[test]
fn both_topological_sorts_are_valid_on_random_dags() {
    let mut rng = SplitMix64::new(707);
    for round in 0..200 {
        let n = 1 + rng.index(20);
        // A hidden random order; edges only go forward in it.
        let mut rank: Vec<usize> = (0..n).collect();
        for i in (1..n).rev() {
            rank.swap(i, rng.index(i + 1));
        }
        let edges: Vec<(usize, usize)> = (0..rng.index(n * 3))
            .filter_map(|_| {
                let (a, b) = (rng.index(n), rng.index(n));
                (rank[a] < rank[b]).then_some((a, b))
            })
            .collect();
        let kahn = topological_sort_kahn(n, &edges).unwrap();
        let dfs = topological_sort_dfs(n, &edges).unwrap();
        assert!(is_topological(n, &edges, &kahn), "kahn, round {round}");
        assert!(is_topological(n, &edges, &dfs), "dfs, round {round}");
        // A DAG has only singleton SCCs.
        assert_eq!(tarjan(n, &edges).unwrap().len(), n);
    }
}

#[test]
fn cycle_answers_agree_across_lessons() {
    let mut rng = SplitMix64::new(808);
    for round in 0..300 {
        let (n, edges) = random_graph(&mut rng);
        let cyclic = has_cycle(n, &edges, true).unwrap();
        assert_eq!(
            topological_sort_kahn(n, &edges).unwrap().is_empty(),
            cyclic,
            "kahn, round {round}"
        );
        assert_eq!(
            topological_sort_dfs(n, &edges).unwrap().is_empty(),
            cyclic,
            "dfs, round {round}"
        );
        // A cycle exists iff some SCC has 2+ vertices or a self-loop.
        let components = kosaraju(n, &edges).unwrap();
        let by_scc = components.iter().any(|c| c.len() > 1) || edges.iter().any(|&(u, v)| u == v);
        assert_eq!(by_scc, cyclic, "scc, round {round}");
    }
}
