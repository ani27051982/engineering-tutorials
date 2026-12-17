//! The error type of the shortest-path lessons that can fail for reasons
//! beyond a bad vertex id (support code, not a lesson).
//!
//! Bellman-Ford and Floyd-Warshall accept negative weights, so they can
//! meet a **negative cycle**, where "shortest distance" has no meaning:
//! going round the cycle once more is always cheaper. A* reads a text grid
//! that can contain an unknown character. Both situations get their own
//! variant; everything the crate-wide [`DsaError`] already describes (a
//! vertex out of range, an empty or ragged grid, a cell outside the grid)
//! is wrapped in [`ShortestPathError::Input`], and `?` converts it.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;
use std::fmt;

/// Why a shortest-path computation has no answer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ShortestPathError {
    /// The input itself is invalid (bad vertex, empty or ragged grid,
    /// start or goal outside the grid).
    Input(DsaError),
    /// A cycle of negative total weight makes distances unbounded below.
    NegativeCycle,
    /// A grid cell holds something other than `.` (open) or `#` (wall).
    InvalidCell {
        /// Row of the cell (0 = first string).
        row: usize,
        /// Column of the cell (character position in the row).
        col: usize,
        /// The character found there.
        found: char,
    },
}

impl From<DsaError> for ShortestPathError {
    fn from(error: DsaError) -> Self {
        ShortestPathError::Input(error)
    }
}

impl fmt::Display for ShortestPathError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ShortestPathError::Input(error) => write!(f, "invalid input: {error}"),
            ShortestPathError::NegativeCycle => {
                write!(
                    f,
                    "the graph has a negative cycle, so shortest paths are undefined"
                )
            }
            ShortestPathError::InvalidCell { row, col, found } => {
                write!(f, "cell ({row}, {col}) is {found:?}, expected '.' or '#'")
            }
        }
    }
}

impl std::error::Error for ShortestPathError {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_and_describes_errors() {
        let wrapped: ShortestPathError = DsaError::Empty.into();
        assert_eq!(wrapped, ShortestPathError::Input(DsaError::Empty));
        assert!(wrapped.to_string().contains("empty"));
        assert!(ShortestPathError::NegativeCycle
            .to_string()
            .contains("negative cycle"));
        let cell = ShortestPathError::InvalidCell {
            row: 1,
            col: 2,
            found: 'x',
        };
        assert_eq!(cell.to_string(), "cell (1, 2) is 'x', expected '.' or '#'");
    }
}
