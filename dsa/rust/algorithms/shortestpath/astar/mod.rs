//! # A* search on a grid
//!
//! Dijkstra explores in every direction equally. A* orders the frontier by
//! `f = g + h`: the cost so far (`g`) plus an *estimate* of the cost still
//! to go (`h`). With an estimate that never overshoots (admissible) and
//! never drops by more than one step's cost per step (consistent), the
//! first time the goal leaves the heap its cost is optimal, and far fewer
//! cells are expanded than with Dijkstra. Here the map is a text grid,
//! moves are up/down/left/right with cost 1, and `h` is the Manhattan
//! distance. O(RC log RC) time, O(RC) space.
//!
//! Author: Animesh Kumar Dubey

use super::error::ShortestPathError;
use crate::DsaError;
use std::cmp::Reverse;
use std::collections::BinaryHeap;

/// The four moves, expanded in this order: up, down, left, right.
const MOVES: [(isize, isize); 4] = [(-1, 0), (1, 0), (0, -1), (0, 1)];

/// Number of moves on a shortest path from `start` to `goal` in `grid`,
/// or `None` if there is no path.
///
/// `grid` is a list of equal-length rows; `.` is open and `#` is a wall.
/// `start` and `goal` are `(row, column)`, row 0 being the first string.
/// A start or goal **on a wall** has no path (`None`, not an error), and
/// `start == goal` on an open cell is 0 moves.
///
/// The heap holds `(f, h, insertion counter, cell)`: smallest `f` first,
/// then the cell closer to the goal, then first-come. Stale entries (a
/// cheaper `g` was found after they were pushed) are skipped when popped.
/// The Manhattan distance is admissible and consistent for 4-way unit
/// moves, so the goal's cost is final when it is popped.
///
/// O(RC log RC) time and O(RC) space for an `R × C` grid (each cell is
/// improved at most a few times; in the worst case A* degrades to
/// Dijkstra).
///
/// # Errors
/// * [`ShortestPathError::Input`] with [`DsaError::Empty`] for a grid with
///   no rows, [`DsaError::LengthMismatch`] for rows of different lengths,
///   and [`DsaError::IndexOutOfBounds`] for a start or goal outside the
///   grid.
/// * [`ShortestPathError::InvalidCell`] for a character other than `.`
///   and `#`.
///
/// ```
/// use dsa::algorithms::shortestpath::astar::astar_grid;
/// let grid = ["....", ".##.", ".#..", "...."];
/// assert_eq!(astar_grid(&grid, (0, 0), (2, 2))?, Some(6));
/// assert_eq!(astar_grid(&[".#.", ".#.", ".#."], (0, 0), (0, 2))?, None);
/// # Ok::<(), dsa::algorithms::shortestpath::error::ShortestPathError>(())
/// ```
pub fn astar_grid(
    grid: &[&str],
    start: (usize, usize),
    goal: (usize, usize),
) -> Result<Option<usize>, ShortestPathError> {
    let (rows, cols) = check_grid(grid)?;
    check_cell(start, rows, cols)?;
    check_cell(goal, rows, cols)?;
    let open = |(r, c): (usize, usize)| grid[r].as_bytes()[c] == b'.';
    if !open(start) || !open(goal) {
        return Ok(None);
    }
    let heuristic = |(r, c): (usize, usize)| r.abs_diff(goal.0) + c.abs_diff(goal.1);
    // best[r * cols + c] = cheapest known number of moves to (r, c).
    let mut best = vec![usize::MAX; rows * cols];
    let mut heap = BinaryHeap::new();
    let mut counter = 0usize;
    best[start.0 * cols + start.1] = 0;
    heap.push(Reverse((
        heuristic(start),
        heuristic(start),
        counter,
        start,
    )));
    while let Some(Reverse((f, h, _, cell))) = heap.pop() {
        let g = f - h;
        if cell == goal {
            return Ok(Some(g));
        }
        if g > best[cell.0 * cols + cell.1] {
            continue; // stale: this cell was reached more cheaply later
        }
        for (dr, dc) in MOVES {
            let (Some(r), Some(c)) = (cell.0.checked_add_signed(dr), cell.1.checked_add_signed(dc))
            else {
                continue; // stepped off the top or left edge
            };
            if r >= rows || c >= cols || !open((r, c)) {
                continue;
            }
            let cost = g + 1;
            if cost < best[r * cols + c] {
                best[r * cols + c] = cost;
                counter += 1;
                let h = heuristic((r, c));
                heap.push(Reverse((cost + h, h, counter, (r, c))));
            }
        }
    }
    Ok(None)
}

/// Validates the grid; returns `(rows, columns)`.
fn check_grid(grid: &[&str]) -> Result<(usize, usize), ShortestPathError> {
    let Some(first) = grid.first() else {
        return Err(DsaError::Empty.into());
    };
    let cols = first.len();
    for (row, line) in grid.iter().enumerate() {
        if let Some((col, found)) = line
            .chars()
            .enumerate()
            .find(|&(_, ch)| ch != '.' && ch != '#')
        {
            return Err(ShortestPathError::InvalidCell { row, col, found });
        }
        // Only ASCII is left, so bytes and characters agree.
        if line.len() != cols {
            return Err(DsaError::LengthMismatch {
                left: cols,
                right: line.len(),
            }
            .into());
        }
    }
    Ok((grid.len(), cols))
}

/// `Ok` if `(row, col)` is inside a `rows × cols` grid.
fn check_cell((row, col): (usize, usize), rows: usize, cols: usize) -> Result<(), DsaError> {
    if row >= rows {
        return Err(DsaError::IndexOutOfBounds {
            index: row,
            len: rows,
        });
    }
    if col >= cols {
        return Err(DsaError::IndexOutOfBounds {
            index: col,
            len: cols,
        });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Breadth-first search on the same grid: the reference answer.
    fn bfs_moves(grid: &[&str], start: (usize, usize), goal: (usize, usize)) -> Option<usize> {
        let (rows, cols) = (grid.len(), grid[0].len());
        let open = |r: usize, c: usize| grid[r].as_bytes()[c] == b'.';
        if !open(start.0, start.1) || !open(goal.0, goal.1) {
            return None;
        }
        let mut dist = vec![vec![None; cols]; rows];
        dist[start.0][start.1] = Some(0);
        let mut queue = std::collections::VecDeque::from([start]);
        while let Some((r, c)) = queue.pop_front() {
            let d = dist[r][c].unwrap();
            for (dr, dc) in MOVES {
                let (nr, nc) = (r as isize + dr, c as isize + dc);
                if nr < 0 || nc < 0 || nr as usize >= rows || nc as usize >= cols {
                    continue;
                }
                let (nr, nc) = (nr as usize, nc as usize);
                if open(nr, nc) && dist[nr][nc].is_none() {
                    dist[nr][nc] = Some(d + 1);
                    queue.push_back((nr, nc));
                }
            }
        }
        dist[goal.0][goal.1]
    }

    #[test]
    fn open_grid_is_manhattan_distance() {
        assert_eq!(
            astar_grid(&["...", "...", "..."], (0, 0), (2, 2)),
            Ok(Some(4))
        );
        assert_eq!(astar_grid(&["..", ".."], (1, 1), (1, 1)), Ok(Some(0)));
    }

    #[test]
    fn heuristic_pointing_into_a_dead_end_still_gives_the_optimum() {
        let grid = [".......", "..###..", "....#..", "..###..", "......."];
        assert_eq!(astar_grid(&grid, (2, 3), (2, 5)), Ok(Some(10)));
        let corridor = [".#...", ".#.#.", ".#.#.", "...#."];
        assert_eq!(astar_grid(&corridor, (0, 0), (0, 4)), Ok(Some(10)));
    }

    #[test]
    fn agrees_with_bfs_on_every_pair_of_a_maze() {
        let maze = ["..#....", ".##.##.", "...#...", "#.#..#.", "...#..."];
        for sr in 0..5 {
            for sc in 0..7 {
                for gr in 0..5 {
                    for gc in 0..7 {
                        assert_eq!(
                            astar_grid(&maze, (sr, sc), (gr, gc)),
                            Ok(bfs_moves(&maze, (sr, sc), (gr, gc))),
                            "({sr},{sc}) -> ({gr},{gc})"
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn walls_at_start_or_goal_mean_no_path() {
        assert_eq!(astar_grid(&["..", ".#"], (0, 0), (1, 1)), Ok(None));
        assert_eq!(astar_grid(&["#.", ".."], (0, 0), (1, 1)), Ok(None));
    }

    #[test]
    fn invalid_grids_and_cells_are_errors() {
        assert_eq!(
            astar_grid(&["..", ".."], (2, 0), (0, 0)),
            Err(ShortestPathError::Input(DsaError::IndexOutOfBounds {
                index: 2,
                len: 2
            }))
        );
        assert!(astar_grid(&["..", ".."], (0, 0), (0, 5)).is_err());
        assert_eq!(
            astar_grid(&[], (0, 0), (0, 0)),
            Err(ShortestPathError::Input(DsaError::Empty))
        );
        assert_eq!(
            astar_grid(&["...", ".."], (0, 0), (0, 1)),
            Err(ShortestPathError::Input(DsaError::LengthMismatch {
                left: 3,
                right: 2
            }))
        );
        assert_eq!(
            astar_grid(&["..", ".x"], (0, 0), (0, 1)),
            Err(ShortestPathError::InvalidCell {
                row: 1,
                col: 1,
                found: 'x'
            })
        );
    }
}
