//! Shortest paths: on random graphs with non-negative weights,
//! Bellman-Ford must agree with Dijkstra, and row `s` of Floyd-Warshall
//! must agree with both. A* must agree with breadth-first distances on
//! random grids (Dijkstra with unit weights, which visits by BFS level).
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::shortestpath::astar::astar_grid;
use dsa::algorithms::shortestpath::bellmanford::bellman_ford;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;

#[test]
fn bellman_ford_dijkstra_and_floyd_warshall_agree() {
    let mut rng = SplitMix64::new(4242);
    for round in 0..150 {
        let directed = round % 2 == 0;
        let n = 1 + rng.index(15);
        let unsigned: Vec<(usize, usize, u64)> = (0..rng.index(n * 3))
            .map(|_| (rng.index(n), rng.index(n), rng.range(0, 20) as u64))
            .collect();
        let signed: Vec<(usize, usize, i64)> =
            unsigned.iter().map(|&(u, v, w)| (u, v, w as i64)).collect();
        let all_pairs = floyd_warshall(n, &signed, directed).unwrap();
        for (source, row) in all_pairs.iter().enumerate() {
            let by_dijkstra: Vec<Option<i64>> = dijkstra(n, &unsigned, directed, source)
                .unwrap()
                .into_iter()
                .map(|d| d.map(|d| d as i64))
                .collect();
            let by_bellman_ford = bellman_ford(n, &signed, directed, source).unwrap();
            assert_eq!(
                by_bellman_ford, by_dijkstra,
                "round {round}, source {source}"
            );
            assert_eq!(*row, by_dijkstra, "round {round}, row {source}");
        }
    }
}

#[test]
fn bellman_ford_matches_floyd_warshall_with_negative_edges_on_dags() {
    // Edges only go from lower to higher ids, so negative weights can never
    // form a cycle and both algorithms must succeed.
    let mut rng = SplitMix64::new(99);
    for round in 0..100 {
        let n = 2 + rng.index(12);
        let edges: Vec<(usize, usize, i64)> = (0..rng.index(n * 3))
            .filter_map(|_| {
                let (a, b) = (rng.index(n), rng.index(n));
                (a < b).then(|| (a, b, rng.range(-10, 10)))
            })
            .collect();
        let all_pairs = floyd_warshall(n, &edges, true).unwrap();
        for (source, row) in all_pairs.iter().enumerate() {
            assert_eq!(
                bellman_ford(n, &edges, true, source).unwrap(),
                *row,
                "round {round}, source {source}"
            );
        }
    }
}

#[test]
fn astar_agrees_with_unit_weight_dijkstra_on_random_grids() {
    let mut rng = SplitMix64::new(5150);
    for round in 0..60 {
        let (rows, cols) = (1 + rng.index(8), 1 + rng.index(8));
        let grid: Vec<String> = (0..rows)
            .map(|_| {
                (0..cols)
                    .map(|_| if rng.index(10) < 3 { '#' } else { '.' })
                    .collect()
            })
            .collect();
        let grid_refs: Vec<&str> = grid.iter().map(String::as_str).collect();
        // The grid as a graph: an edge between 4-neighbouring open cells.
        let id = |r: usize, c: usize| r * cols + c;
        let open = |r: usize, c: usize| grid[r].as_bytes()[c] == b'.';
        let mut edges = Vec::new();
        for r in 0..rows {
            for c in 0..cols {
                if open(r, c) && r + 1 < rows && open(r + 1, c) {
                    edges.push((id(r, c), id(r + 1, c)));
                }
                if open(r, c) && c + 1 < cols && open(r, c + 1) {
                    edges.push((id(r, c), id(r, c + 1)));
                }
            }
        }
        let start = (rng.index(rows), rng.index(cols));
        let goal = (rng.index(rows), rng.index(cols));
        // Breadth-first distance of the goal (unit weights).
        let expected = if open(start.0, start.1) && open(goal.0, goal.1) {
            dijkstra(rows * cols, &edges, false, id(start.0, start.1)).unwrap()[id(goal.0, goal.1)]
                .map(|d| d as usize)
        } else {
            None
        };
        assert_eq!(
            astar_grid(&grid_refs, start, goal),
            Ok(expected),
            "round {round}: {grid:?}"
        );
    }
}
