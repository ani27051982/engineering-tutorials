//! `algorithms/backtracking.json`: N-Queens (count, and every solution for
//! n <= 6), sudoku, permutations, subsets and rat in a maze, all in the
//! exact order the contract fixes. `"error"` means the call must fail.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{error, field, int, ints, list, load, result, text};
use dsa::algorithms::backtracking::nqueens::{n_queens_count, n_queens_solutions};
use dsa::algorithms::backtracking::permutations::permutations;
use dsa::algorithms::backtracking::ratinamaze::rat_in_maze;
use dsa::algorithms::backtracking::subsets::subsets;
use dsa::algorithms::backtracking::sudokusolver::{parse_grid, sudoku_solve};
use serde_json::Value;

/// A JSON list of integer lists.
fn rows(value: &Value) -> Vec<Vec<i64>> {
    value
        .as_array()
        .expect("a list of lists")
        .iter()
        .map(ints)
        .collect()
}

#[test]
fn n_queens_fixture() {
    let fixture = load("algorithms/backtracking.json");
    let cases = list(&fixture, "n_queens");
    assert!(!cases.is_empty());
    for case in cases {
        let n = int(field(case, "n"));
        // A negative board size cannot be a usize: the type rejects it,
        // which is this crate's "error" (as for negative indexes).
        let Ok(size) = usize::try_from(n) else {
            assert_eq!(field(case, "count"), &error(), "n_queens({n})");
            assert_eq!(field(case, "solutions"), &error(), "n_queens({n})");
            continue;
        };
        assert_eq!(
            n_queens_count(size) as i64,
            int(field(case, "count")),
            "n_queens_count({n})"
        );
        if let Some(solutions) = case.get("solutions") {
            assert_eq!(
                &Value::from(n_queens_solutions(size)),
                solutions,
                "n_queens_solutions({n})"
            );
        }
    }
}

#[test]
fn sudoku_fixture() {
    let fixture = load("algorithms/backtracking.json");
    let cases = list(&fixture, "sudoku");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let grid = rows(field(case, "grid"));
        let got = match parse_grid(&grid).and_then(|g| sudoku_solve(&g)) {
            Ok(solved) => Value::from(solved.iter().map(|row| row.to_vec()).collect::<Vec<_>>()),
            Err(_) => error(),
        };
        assert_eq!(&got, field(case, "expected"), "sudoku/{name}");
    }
}

#[test]
fn permutations_fixture() {
    let fixture = load("algorithms/backtracking.json");
    let cases = list(&fixture, "permutations");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let items = ints(field(case, "items"));
        assert_eq!(
            permutations(&items),
            rows(field(case, "expected")),
            "permutations/{name}"
        );
    }
}

#[test]
fn subsets_fixture() {
    let fixture = load("algorithms/backtracking.json");
    let cases = list(&fixture, "subsets");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let items = ints(field(case, "items"));
        assert_eq!(
            subsets(&items),
            rows(field(case, "expected")),
            "subsets/{name}"
        );
    }
}

#[test]
fn rat_in_maze_fixture() {
    let fixture = load("algorithms/backtracking.json");
    let cases = list(&fixture, "rat_in_maze");
    assert!(!cases.is_empty());
    for case in cases {
        let name = text(field(case, "name"));
        let grid = rows(field(case, "grid"));
        assert_eq!(
            &result(rat_in_maze(&grid)),
            field(case, "expected"),
            "rat_in_maze/{name}"
        );
    }
}
