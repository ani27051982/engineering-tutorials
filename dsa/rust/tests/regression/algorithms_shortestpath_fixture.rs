//! `algorithms/shortestpath.json`: `dijkstra` (unreachable = `-1`),
//! `bellman_ford` and `floyd_warshall` (unreachable = `null`) and `astar`
//! (no path = `-1`). `Err`, and inputs a Rust type cannot hold (a negative
//! Dijkstra weight, a negative grid coordinate), are `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::core_regression_helpers::{
    cell, directed, name, nullable, or_error, signed_edges, source, unsigned_edges, vertex_count,
};
use crate::support::{field, list, load, text};
use dsa::algorithms::shortestpath::astar::astar_grid;
use dsa::algorithms::shortestpath::bellmanford::bellman_ford;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;
use serde_json::Value;

/// A row of distances with `None` written as `null`.
fn nullable_row(row: Vec<Option<i64>>) -> Value {
    Value::from(row.into_iter().map(nullable).collect::<Vec<_>>())
}

#[test]
fn dijkstra_fixture() {
    let fixture = load("algorithms/shortestpath.json");
    for case in list(&fixture, "dijkstra") {
        let d = directed(case);
        let inputs = vertex_count(case)
            .zip(unsigned_edges(case))
            .zip(source(case));
        let got = or_error(inputs, |((n, edges), s)| {
            dijkstra(n, &edges, d, s).map(|distances| {
                let row: Vec<i64> = distances
                    .into_iter()
                    .map(|x| x.map_or(-1, |x| x as i64))
                    .collect();
                Value::from(row)
            })
        });
        assert_eq!(got, *field(case, "distances"), "dijkstra/{}", name(case));
    }
}

#[test]
fn bellman_ford_fixture() {
    let fixture = load("algorithms/shortestpath.json");
    for case in list(&fixture, "bellman_ford") {
        let d = directed(case);
        let inputs = vertex_count(case).zip(signed_edges(case)).zip(source(case));
        let got = or_error(inputs, |((n, edges), s)| {
            bellman_ford(n, &edges, d, s).map(nullable_row)
        });
        assert_eq!(
            got,
            *field(case, "distances"),
            "bellman_ford/{}",
            name(case)
        );
    }
}

#[test]
fn floyd_warshall_fixture() {
    let fixture = load("algorithms/shortestpath.json");
    for case in list(&fixture, "floyd_warshall") {
        let d = directed(case);
        let inputs = vertex_count(case).zip(signed_edges(case));
        let got = or_error(inputs, |(n, edges)| {
            floyd_warshall(n, &edges, d)
                .map(|matrix| Value::from(matrix.into_iter().map(nullable_row).collect::<Vec<_>>()))
        });
        assert_eq!(
            got,
            *field(case, "expected"),
            "floyd_warshall/{}",
            name(case)
        );
    }
}

#[test]
fn astar_fixture() {
    let fixture = load("algorithms/shortestpath.json");
    for case in list(&fixture, "astar") {
        let grid: Vec<&str> = list(case, "grid").iter().map(text).collect();
        let inputs = cell(field(case, "start")).zip(cell(field(case, "goal")));
        let got = or_error(inputs, |(start, goal)| {
            astar_grid(&grid, start, goal).map(|moves| moves.map_or(Value::from(-1), Value::from))
        });
        assert_eq!(got, *field(case, "expected"), "astar/{}", name(case));
    }
}
