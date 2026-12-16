//! Graph + queue: BFS, DFS and Dijkstra must agree on which vertices are
//! reachable, on random directed and undirected graphs.

use crate::support::SplitMix64;
use dsa::algorithms::graph::Graph;
use std::collections::BTreeSet;

fn random_graph(rng: &mut SplitMix64, directed: bool) -> Graph {
    let n = 1 + rng.index(25);
    let mut graph = Graph::new(n, directed);
    // Sparse on purpose, so that some vertices are unreachable.
    for _ in 0..rng.index(n * 2) {
        let (u, v) = (rng.index(n), rng.index(n));
        let weight = rng.range(0, 9) as u64;
        graph
            .add_weighted_edge(u, v, weight)
            .expect("vertices in range");
    }
    graph
}

#[test]
fn bfs_dfs_and_dijkstra_reach_the_same_vertices() {
    let mut rng = SplitMix64::new(5);
    for round in 0..120 {
        let directed = round % 2 == 0;
        let graph = random_graph(&mut rng, directed);
        let source = rng.index(graph.vertex_count());

        let bfs: BTreeSet<usize> = graph.bfs(source).unwrap().into_iter().collect();
        let dfs: BTreeSet<usize> = graph.dfs(source).unwrap().into_iter().collect();
        let reached_by_dijkstra: BTreeSet<usize> = graph
            .dijkstra(source)
            .unwrap()
            .iter()
            .enumerate()
            .filter_map(|(v, d)| d.map(|_| v))
            .collect();

        assert_eq!(bfs, dfs, "round {round}");
        assert_eq!(bfs, reached_by_dijkstra, "round {round}");
        assert!(bfs.contains(&source));
        // Each traversal lists every reachable vertex exactly once.
        assert_eq!(graph.bfs(source).unwrap().len(), bfs.len());
        assert_eq!(graph.dfs(source).unwrap().len(), dfs.len());
    }
}

#[test]
fn bfs_on_a_wide_star_grows_the_tutorial_queue() {
    // 1,000 leaves are enqueued before any is dequeued, so the circular
    // buffer behind BFS must grow (4 -> 8 -> ... -> 1024) and keep order.
    let mut star = Graph::new(1_001, false);
    for leaf in 1..=1_000 {
        star.add_edge(0, leaf).unwrap();
    }
    assert_eq!(star.bfs(0).unwrap(), (0..=1_000).collect::<Vec<_>>());
}

#[test]
fn topological_order_respects_random_dag_edges() {
    let mut rng = SplitMix64::new(77);
    for _ in 0..50 {
        let n = 1 + rng.index(20);
        let mut dag = Graph::new(n, true);
        let mut edges = Vec::new();
        for _ in 0..rng.index(n * 3) {
            let (a, b) = (rng.index(n), rng.index(n));
            // Only "low -> high" edges, so the graph cannot have a cycle.
            if a < b {
                dag.add_edge(a, b).unwrap();
                edges.push((a, b));
            }
        }
        let order = dag.topological_sort();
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
