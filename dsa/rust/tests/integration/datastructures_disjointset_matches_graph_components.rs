//! Disjoint set + graph + deque: union-find over a random edge list must
//! give the same groups as breadth-first search over the adjacency-list
//! graph built from the same edges (with the deque as the BFS queue), and
//! the adjacency matrix must hold exactly the same edges.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::datastructures::disjointset::DisjointSet;
use dsa::datastructures::graph::adjacencylist::AdjacencyListGraph;
use dsa::datastructures::graph::adjacencymatrix::AdjacencyMatrixGraph;
use dsa::datastructures::graph::Graph;
use dsa::datastructures::queue::deque::Deque;

/// Connected components by BFS, each sorted, ordered by smallest vertex.
fn bfs_components(graph: &impl Graph) -> Vec<Vec<usize>> {
    let n = graph.vertex_count();
    let mut seen = vec![false; n];
    let mut components = Vec::new();
    for start in 0..n {
        if seen[start] {
            continue;
        }
        seen[start] = true;
        let mut component = Vec::new();
        let mut queue = Deque::new();
        queue.push_back(start);
        while let Ok(u) = queue.pop_front() {
            component.push(u);
            for v in graph.neighbors(u).unwrap() {
                if !seen[v] {
                    seen[v] = true;
                    queue.push_back(v);
                }
            }
        }
        component.sort_unstable();
        components.push(component);
    }
    components
}

#[test]
fn union_find_groups_equal_bfs_components() {
    let mut rng = SplitMix64::new(601);
    for _ in 0..40 {
        let n = 1 + rng.index(30);
        let mut sets = DisjointSet::new(n);
        let mut list = AdjacencyListGraph::new(n, false);
        let mut matrix = AdjacencyMatrixGraph::new(n, false);
        for _ in 0..rng.index(2 * n) {
            let (u, v) = (rng.index(n), rng.index(n));
            if u == v {
                continue;
            }
            let added = list.add_edge(u, v).unwrap();
            assert_eq!(matrix.add_edge(u, v), Ok(added));
            // A new edge inside one component closes a cycle: union says so.
            let merged = sets.union(u, v).unwrap();
            assert!(added || !merged);
        }
        assert_eq!(sets.groups(), bfs_components(&list));
        assert_eq!(sets.count(), bfs_components(&matrix).len());
        assert_eq!(list.edges(), matrix.edges());
    }
}
