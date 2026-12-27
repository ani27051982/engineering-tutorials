//! The one error type shared by every topic in the crate.
//!
//! A single enum keeps the lessons simple: a learner sees the same error
//! names in the dynamic array, the stack and the graph, and code that mixes
//! topics (see the integration tests) can propagate errors with `?`.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Everything that can go wrong in this crate.
///
/// Each variant carries enough context to produce a helpful message, which
/// is what idiomatic Rust errors do instead of a bare string.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum DsaError {
    /// An index was outside the valid range `0..len` (or `0..=len` for insert).
    IndexOutOfBounds {
        /// The index that was asked for.
        index: usize,
        /// The number of elements at the time of the call.
        len: usize,
    },
    /// The operation needs at least one element (pop, peek, min, max...).
    Empty,
    /// A graph vertex id was not in `0..vertex_count`.
    VertexOutOfRange {
        /// The vertex id that was passed in.
        vertex: usize,
        /// How many vertices the graph has.
        vertex_count: usize,
    },
    /// Two slices that must be parallel (for example knapsack weights and
    /// values) had different lengths.
    LengthMismatch {
        /// Length of the first slice.
        left: usize,
        /// Length of the second slice.
        right: usize,
    },
    /// Counting sort was asked to allocate a count table larger than its
    /// documented limit.
    RangeTooLarge {
        /// `max - min + 1` of the input.
        range: u128,
        /// The largest range the function accepts.
        limit: u128,
    },
    /// The exact answer does not fit in the return type. Reported instead of a
    /// panic (debug build) or a wrapped number (release build).
    Overflow,
}

impl fmt::Display for DsaError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DsaError::IndexOutOfBounds { index, len } => {
                write!(f, "index {index} is out of bounds for length {len}")
            }
            DsaError::Empty => write!(f, "the collection is empty"),
            DsaError::VertexOutOfRange {
                vertex,
                vertex_count,
            } => {
                write!(f, "vertex {vertex} is not in 0..{vertex_count}")
            }
            DsaError::LengthMismatch { left, right } => {
                write!(
                    f,
                    "slices must have the same length, got {left} and {right}"
                )
            }
            DsaError::RangeTooLarge { range, limit } => {
                write!(f, "value range {range} exceeds the limit of {limit}")
            }
            DsaError::Overflow => write!(f, "the result does not fit in the return type"),
        }
    }
}

impl std::error::Error for DsaError {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn display_messages_name_the_problem() {
        let e = DsaError::IndexOutOfBounds { index: 5, len: 2 };
        assert_eq!(e.to_string(), "index 5 is out of bounds for length 2");
        assert_eq!(DsaError::Empty.to_string(), "the collection is empty");
        let e = DsaError::VertexOutOfRange {
            vertex: 9,
            vertex_count: 3,
        };
        assert_eq!(e.to_string(), "vertex 9 is not in 0..3");
        let text = DsaError::Overflow.to_string();
        assert_eq!(text, "the result does not fit in the return type");
    }

    #[test]
    fn is_a_std_error() {
        // Boxing proves the trait impl exists, so `?` works with Box<dyn Error>.
        let boxed: Box<dyn std::error::Error> = Box::new(DsaError::Empty);
        assert!(boxed.to_string().contains("empty"));
    }
}
