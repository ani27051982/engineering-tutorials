//! `algorithms/minimumspanningtree.json`, key `mst`. Kruskal must return
//! exactly `kruskal_edges` (order and orientation). Prim must match
//! `total_weight` and `edge_count`, and `normalised_edges` when
//! `mst_unique` is true (with several MSTs it may pick another one); its
//! edges must also form a forest. An invalid graph fails for both.
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::{name, signed_edges, vertex_count};
use crate::support::{boolean, field, int, list, load, uint};
use dsa::algorithms::minimumspanningtree::kruskal::kruskal;
use dsa::algorithms::minimumspanningtree::prim::prim;
use serde_json::Value;

type WeightedEdge = (usize, usize, i64);

/// A JSON list of `[u, v, w]` edges.
fn edge_list(value: &Value) -> Vec<WeightedEdge> {
    value
        .as_array()
        .expect("a list of edges")
        .iter()
        .map(|e| (uint(&e[0]), uint(&e[1]), int(&e[2])))
        .collect()
}

/// `[min(u, v), max(u, v), w]` for each edge, sorted.
fn normalise(edges: &[WeightedEdge]) -> Vec<WeightedEdge> {
    let mut out: Vec<WeightedEdge> = edges
        .iter()
        .map(|&(u, v, w)| (u.min(v), u.max(v), w))
        .collect();
    out.sort_unstable();
    out
}

/// `true` if no edge joins two vertices that earlier edges already
/// connected (checked with a tiny union-find).
fn is_forest(n: usize, edges: &[WeightedEdge]) -> bool {
    let mut parent: Vec<usize> = (0..n).collect();
    fn root(parent: &mut [usize], mut x: usize) -> usize {
        while parent[x] != x {
            x = parent[x];
        }
        x
    }
    edges.iter().all(|&(u, v, _)| {
        let (ru, rv) = (root(&mut parent, u), root(&mut parent, v));
        parent[ru] = rv;
        ru != rv
    })
}

#[test]
fn mst_fixture() {
    let fixture = load("algorithms/minimumspanningtree.json");
    for case in list(&fixture, "mst") {
        let label = name(case);
        let inputs = vertex_count(case).zip(signed_edges(case));
        if field(case, "kruskal_edges") == "error" {
            let failed = |f: fn(usize, &[WeightedEdge]) -> Result<Vec<WeightedEdge>, _>| {
                inputs
                    .as_ref()
                    .is_none_or(|(n, edges)| f(*n, edges).is_err())
            };
            assert!(failed(kruskal), "kruskal/{label} should fail");
            assert!(failed(prim), "prim/{label} should fail");
            continue;
        }
        let (n, edges) = inputs.expect("valid inputs");
        let total = int(field(case, "total_weight"));
        let count = uint(field(case, "edge_count"));

        let by_kruskal = kruskal(n, &edges).unwrap();
        assert_eq!(
            by_kruskal,
            edge_list(field(case, "kruskal_edges")),
            "kruskal/{label}"
        );
        assert_eq!(
            by_kruskal.iter().map(|e| e.2).sum::<i64>(),
            total,
            "kruskal/{label}"
        );
        assert_eq!(by_kruskal.len(), count, "kruskal/{label}");

        let by_prim = prim(n, &edges).unwrap();
        assert_eq!(
            by_prim.iter().map(|e| e.2).sum::<i64>(),
            total,
            "prim/{label}"
        );
        assert_eq!(by_prim.len(), count, "prim/{label}");
        assert!(is_forest(n, &by_prim), "prim/{label}: not a forest");
        if boolean(field(case, "mst_unique")) {
            assert_eq!(
                normalise(&by_prim),
                edge_list(field(case, "normalised_edges")),
                "prim/{label}"
            );
            assert_eq!(normalise(&by_kruskal), normalise(&by_prim), "{label}");
        }
    }
}
