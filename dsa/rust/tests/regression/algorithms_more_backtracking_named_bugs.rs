//! Named regressions for the backtracking lessons. Each test name states
//! the bug it guards against; the comment says how the buggy version fails.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, ints, list, load, text, with_small_stack};
use dsa::algorithms::backtracking::nqueens::{n_queens_count, n_queens_solutions};
use dsa::algorithms::backtracking::permutations::permutations;
use dsa::algorithms::backtracking::ratinamaze::rat_in_maze;
use dsa::algorithms::backtracking::subsets::subsets;
use dsa::algorithms::backtracking::sudokusolver::{parse_grid, sudoku_solve, SudokuError};

#[test]
fn n_queens_checks_both_diagonal_directions() {
    // Bug: checking only row - col lets queens attack along row + col;
    // n = 4 would report more than 2 boards and n = 8 more than 92.
    assert_eq!(n_queens_count(4), 2);
    assert_eq!(n_queens_count(8), 92);
}

#[test]
fn n_queens_two_and_three_have_no_partial_boards() {
    // Bug: emitting the board when a row has no safe column returns
    // incomplete placements.
    assert!(n_queens_solutions(2).is_empty());
    assert!(n_queens_solutions(3).is_empty());
}

#[test]
fn sudoku_rejects_clashing_givens() {
    // Bug: without checking the givens first the solver happily "solves"
    // around two 5s in the same row (or fails with a misleading error).
    let mut grid = [[0u8; 9]; 9];
    grid[0][0] = 5;
    grid[0][8] = 5;
    assert!(matches!(
        sudoku_solve(&grid),
        Err(SudokuError::ClashingGivens { .. })
    ));
}

#[test]
fn sudoku_restores_cells_when_backtracking() {
    // Bug: leaving a tried digit in a cell after a dead end makes the
    // checks for earlier cells see a phantom digit, so the search wrongly
    // rejects the true digits. The fixture's puzzle needs real
    // backtracking and has exactly one solution.
    let fixture = load("algorithms/backtracking.json");
    let case = &list(&fixture, "sudoku")[0];
    assert_eq!(text(field(case, "name")), "unique solution");
    let rows: Vec<Vec<i64>> = list(case, "grid").iter().map(ints).collect();
    let solved = sudoku_solve(&parse_grid(&rows).unwrap()).expect("solvable");
    let expected: Vec<Vec<i64>> = list(case, "expected").iter().map(ints).collect();
    for (row, want) in solved.iter().zip(&expected) {
        let row: Vec<i64> = row.iter().map(|&d| i64::from(d)).collect();
        assert_eq!(&row, want);
    }
}

#[test]
fn permutations_choose_positions_in_index_order_not_by_swapping() {
    // Bug: swap-based generation gives [3,1,2], [3,2,1], [1,3,2], [1,2,3],
    // [2,1,3], [2,3,1]: the same set in a different order.
    assert_eq!(
        permutations(&[3, 1, 2]),
        vec![
            vec![3, 1, 2],
            vec![3, 2, 1],
            vec![1, 3, 2],
            vec![1, 2, 3],
            vec![2, 3, 1],
            vec![2, 1, 3]
        ]
    );
}

#[test]
fn subsets_emit_at_every_node_and_copy_the_current_list() {
    // Bugs: emitting only at leaves of an include/exclude tree gives a
    // different order; pushing the live list makes every entry empty.
    assert_eq!(subsets(&[1, 2]), vec![vec![], vec![1], vec![1, 2], vec![2]]);
}

#[test]
fn rat_in_maze_tries_up_and_left_too() {
    // Bug: allowing only D and R finds no path through this snake.
    let maze = vec![
        vec![1, 1, 1],
        vec![0, 0, 1],
        vec![1, 1, 1],
        vec![1, 0, 0],
        vec![1, 1, 1],
    ];
    assert_eq!(rat_in_maze(&maze).unwrap(), ["RRDDLLDDRR"]);
}

#[test]
fn rat_in_maze_unmarks_cells_on_the_way_back() {
    // Bug: never unmarking a visited cell lets only the first path use it:
    // an open 3x3 grid has 12 simple paths, not 1 or 2.
    assert_eq!(rat_in_maze(&vec![vec![1; 3]; 3]).unwrap().len(), 12);
}

#[test]
fn n_queens_and_permutations_recurse_only_n_deep() {
    // Depth is the board size or the list length, so a small stack is fine.
    with_small_stack(|| {
        assert_eq!(n_queens_count(9), 352);
        assert_eq!(permutations(&[1, 2, 3, 4, 5, 6, 7]).len(), 5040);
    });
}
