//! # Matrix
//!
//! A rectangular grid of `i64` values with `rows × cols` entries, stored
//! **row-major** in one flat `Vec`: entry `(i, j)` is `data[i * cols + j]`.
//! One allocation, rows next to each other in memory, which is also how C,
//! NumPy and most graphics code lay matrices out.
//!
//! A valid matrix is either empty (0 × 0, written `[]`) or a non-empty list
//! of non-empty rows that all have the same length. `[[]]` and ragged rows
//! are rejected when the matrix is built, so every operation can trust the
//! shape.
//!
//! | Operation | Result shape | Time |
//! |---|---|---|
//! | `add` | m × n + m × n → m × n | O(mn) |
//! | `multiply` | (m × k)(k × n) → m × n | O(mnk) |
//! | `transpose` | m × n → n × m | O(mn) |
//! | `rotate_clockwise` | m × n → n × m | O(mn) |
//! | `spiral_order` | m·n values | O(mn) |
//! | `search_sorted` | position | O(m + n) |
//!
//! Multiplication by the definition is O(n³) for square matrices; Strassen's
//! divide-and-conquer algorithm (in `algorithms/divideandconquer`) does
//! better on large ones.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why a matrix could not be built or combined.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MatrixError {
    /// A row has no entries (`[[]]`); only the whole matrix may be empty.
    EmptyRow {
        /// Index of the empty row.
        row: usize,
    },
    /// A row's length differs from the first row's.
    Ragged {
        /// Index of the offending row.
        row: usize,
        /// Length of row 0.
        expected: usize,
        /// Length of this row.
        found: usize,
    },
    /// `add` of matrices with different shapes.
    ShapeMismatch {
        /// `(rows, cols)` of the left operand.
        left: (usize, usize),
        /// `(rows, cols)` of the right operand.
        right: (usize, usize),
    },
    /// `multiply` where the left's column count is not the right's row count.
    InnerDimensionMismatch {
        /// Columns of the left operand.
        left_cols: usize,
        /// Rows of the right operand.
        right_rows: usize,
    },
}

impl fmt::Display for MatrixError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            MatrixError::EmptyRow { row } => write!(f, "row {row} is empty"),
            MatrixError::Ragged {
                row,
                expected,
                found,
            } => write!(f, "row {row} has {found} entries, expected {expected}"),
            MatrixError::ShapeMismatch { left, right } => write!(
                f,
                "cannot add a {}x{} matrix to a {}x{} matrix",
                left.0, left.1, right.0, right.1
            ),
            MatrixError::InnerDimensionMismatch {
                left_cols,
                right_rows,
            } => write!(
                f,
                "cannot multiply: {left_cols} columns on the left, {right_rows} rows on the right"
            ),
        }
    }
}

impl std::error::Error for MatrixError {}

/// A dense `rows × cols` matrix of `i64`.
///
/// Invariant: `data.len() == rows * cols`, and `rows == 0` exactly when
/// `cols == 0`.
///
/// ```
/// use dsa::datastructures::matrix::Matrix;
///
/// let a = Matrix::from_rows(&[vec![1, 2, 3], vec![4, 5, 6]]).unwrap();
/// assert_eq!(a.transpose().to_rows(), vec![vec![1, 4], vec![2, 5], vec![3, 6]]);
/// assert_eq!(a.rotate_clockwise().to_rows(), vec![vec![4, 1], vec![5, 2], vec![6, 3]]);
/// assert_eq!(a.spiral_order(), vec![1, 2, 3, 6, 5, 4]);
/// let product = a.multiply(&a.transpose()).unwrap();
/// assert_eq!(product.to_rows(), vec![vec![14, 32], vec![32, 77]]);
/// assert_eq!(a.search_sorted(5), Some((1, 1)));
/// ```
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Matrix {
    rows: usize,
    cols: usize,
    data: Vec<i64>,
}

impl Matrix {
    /// Builds a matrix from a list of rows, checking the shape. O(mn).
    ///
    /// # Errors
    /// [`MatrixError::EmptyRow`] for a row with no entries (as in `[[]]`),
    /// [`MatrixError::Ragged`] for rows of different lengths.
    pub fn from_rows(rows: &[Vec<i64>]) -> Result<Self, MatrixError> {
        let cols = rows.first().map_or(0, Vec::len);
        for (row, values) in rows.iter().enumerate() {
            if values.is_empty() {
                return Err(MatrixError::EmptyRow { row });
            }
            if values.len() != cols {
                return Err(MatrixError::Ragged {
                    row,
                    expected: cols,
                    found: values.len(),
                });
            }
        }
        Ok(Self {
            rows: rows.len(),
            cols,
            data: rows.concat(),
        })
    }

    /// A `rows × cols` matrix whose entry `(i, j)` is `entry(i, j)`.
    fn from_fn(rows: usize, cols: usize, entry: impl Fn(usize, usize) -> i64) -> Self {
        let data = (0..rows)
            .flat_map(|i| (0..cols).map(move |j| (i, j)))
            .map(|(i, j)| entry(i, j))
            .collect();
        Self { rows, cols, data }
    }

    /// The rows as nested vectors; a 0 × 0 matrix gives `[]`. O(mn).
    pub fn to_rows(&self) -> Vec<Vec<i64>> {
        if self.cols == 0 {
            return Vec::new();
        }
        self.data.chunks(self.cols).map(<[i64]>::to_vec).collect()
    }

    /// `(rows, cols)`. O(1).
    pub fn shape(&self) -> (usize, usize) {
        (self.rows, self.cols)
    }

    /// Entry `(i, j)`, or `None` outside the matrix. O(1).
    pub fn get(&self, i: usize, j: usize) -> Option<i64> {
        (i < self.rows && j < self.cols).then(|| self.at(i, j))
    }

    /// Entry `(i, j)` for indices known to be inside.
    fn at(&self, i: usize, j: usize) -> i64 {
        self.data[i * self.cols + j]
    }

    /// Element-wise sum. O(mn).
    ///
    /// # Errors
    /// [`MatrixError::ShapeMismatch`] unless both shapes are equal.
    pub fn add(&self, other: &Matrix) -> Result<Matrix, MatrixError> {
        if self.shape() != other.shape() {
            return Err(MatrixError::ShapeMismatch {
                left: self.shape(),
                right: other.shape(),
            });
        }
        let data = self
            .data
            .iter()
            .zip(&other.data)
            .map(|(a, b)| a + b)
            .collect();
        Ok(Matrix { data, ..*self })
    }

    /// Matrix product: `(m × k)·(k × n) → m × n`, entry `(i, j)` is the dot
    /// product of row `i` of `self` and column `j` of `other`. `[]·[]` is
    /// `[]`. O(mnk).
    ///
    /// # Errors
    /// [`MatrixError::InnerDimensionMismatch`] unless `self.cols ==
    /// other.rows` (a 2 × 3 times a 2 × 3 is undefined, even though the
    /// shapes are equal).
    pub fn multiply(&self, other: &Matrix) -> Result<Matrix, MatrixError> {
        if self.cols != other.rows {
            return Err(MatrixError::InnerDimensionMismatch {
                left_cols: self.cols,
                right_rows: other.rows,
            });
        }
        Ok(Matrix::from_fn(self.rows, other.cols, |i, j| {
            (0..self.cols).map(|t| self.at(i, t) * other.at(t, j)).sum()
        }))
    }

    /// Rows become columns: `out[j][i] = a[i][j]`, m × n → n × m. O(mn).
    pub fn transpose(&self) -> Matrix {
        Matrix::from_fn(self.cols, self.rows, |j, i| self.at(i, j))
    }

    /// A new matrix rotated 90° clockwise, m × n → n × m:
    /// `out[j][m − 1 − i] = a[i][j]`, so row `j` of the result is column `j`
    /// of the input read bottom-up. (Equivalently: transpose, then reverse
    /// each row.) O(mn).
    pub fn rotate_clockwise(&self) -> Matrix {
        let m = self.rows;
        Matrix::from_fn(self.cols, m, |j, k| self.at(m - 1 - k, j))
    }

    /// The entries in clockwise spiral order from the top-left: top row left
    /// to right, right column down, bottom row right to left, left column
    /// up, then the same one ring further in. O(mn).
    ///
    /// When the remaining part is a single row or a single column, the
    /// "bottom row" or "left column" step would walk it a second time
    /// backwards, so those steps only run when the ring has two rows / two
    /// columns.
    pub fn spiral_order(&self) -> Vec<i64> {
        let mut out = Vec::with_capacity(self.data.len());
        if self.data.is_empty() {
            return out;
        }
        // Inclusive bounds of the current ring, as signed numbers because
        // `bottom` and `right` drop below `top` and `left` at the end.
        let (mut top, mut bottom) = (0_isize, self.rows as isize - 1);
        let (mut left, mut right) = (0_isize, self.cols as isize - 1);
        let at = |i: isize, j: isize| self.at(i as usize, j as usize);
        while top <= bottom && left <= right {
            out.extend((left..=right).map(|j| at(top, j)));
            out.extend((top + 1..=bottom).map(|i| at(i, right)));
            if top < bottom {
                out.extend((left..right).rev().map(|j| at(bottom, j)));
            }
            if left < right {
                out.extend((top + 1..bottom).rev().map(|i| at(i, left)));
            }
            top += 1;
            bottom -= 1;
            left += 1;
            right -= 1;
        }
        out
    }

    /// Finds `target` in a matrix whose rows and columns are both ascending,
    /// with the **staircase** walk: start at the top-right corner; equal →
    /// found; larger → move left (everything below is larger still); smaller
    /// → move down (everything to the left is smaller still). Each step
    /// discards a row or a column, so O(m + n). Returns the first position
    /// the walk meets, which is the canonical answer when `target` repeats.
    pub fn search_sorted(&self, target: i64) -> Option<(usize, usize)> {
        if self.data.is_empty() {
            return None;
        }
        let (mut i, mut j) = (0, self.cols - 1);
        while i < self.rows {
            let value = self.at(i, j);
            if value == target {
                return Some((i, j));
            }
            if value > target {
                if j == 0 {
                    return None; // walked off the left edge
                }
                j -= 1;
            } else {
                i += 1;
            }
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn m(rows: &[&[i64]]) -> Matrix {
        let rows: Vec<Vec<i64>> = rows.iter().map(|r| r.to_vec()).collect();
        Matrix::from_rows(&rows).expect("valid matrix")
    }

    #[test]
    fn validation() {
        assert_eq!(Matrix::from_rows(&[]).unwrap().shape(), (0, 0));
        assert_eq!(
            Matrix::from_rows(&[vec![]]),
            Err(MatrixError::EmptyRow { row: 0 })
        );
        assert_eq!(
            Matrix::from_rows(&[vec![1, 2], vec![3]]),
            Err(MatrixError::Ragged {
                row: 1,
                expected: 2,
                found: 1
            })
        );
        assert_eq!(m(&[&[1, 2], &[3, 4]]).get(1, 0), Some(3));
        assert_eq!(m(&[&[1]]).get(1, 0), None);
    }

    #[test]
    fn empty_matrix_operations() {
        let e = Matrix::from_rows(&[]).unwrap();
        assert!(e.add(&e).unwrap().to_rows().is_empty());
        assert!(e.multiply(&e).unwrap().to_rows().is_empty());
        assert!(e.transpose().to_rows().is_empty());
        assert!(e.rotate_clockwise().to_rows().is_empty());
        assert!(e.spiral_order().is_empty());
        assert_eq!(e.search_sorted(1), None);
    }

    #[test]
    fn add_and_multiply_check_shapes() {
        let a = m(&[&[1, 2, 3], &[4, 5, 6]]);
        assert_eq!(
            a.add(&a).unwrap().to_rows(),
            vec![vec![2, 4, 6], vec![8, 10, 12]]
        );
        assert!(a.add(&a.transpose()).is_err());
        assert_eq!(
            a.multiply(&a),
            Err(MatrixError::InnerDimensionMismatch {
                left_cols: 3,
                right_rows: 2
            })
        );
        let identity = m(&[&[1, 0, 0], &[0, 1, 0], &[0, 0, 1]]);
        assert_eq!(a.multiply(&identity).unwrap(), a);
        let column = m(&[&[1], &[2], &[3]]);
        assert_eq!(
            a.multiply(&column).unwrap().to_rows(),
            vec![vec![14], vec![32]]
        );
    }

    #[test]
    fn rotate_rectangular_swaps_dimensions() {
        let a = m(&[&[1, 2, 3, 4], &[5, 6, 7, 8]]);
        let r = a.rotate_clockwise();
        assert_eq!(r.shape(), (4, 2));
        assert_eq!(
            r.to_rows(),
            vec![vec![5, 1], vec![6, 2], vec![7, 3], vec![8, 4]]
        );
        let full_turn = r.rotate_clockwise().rotate_clockwise().rotate_clockwise();
        assert_eq!(full_turn, a);
    }

    #[test]
    fn spiral_does_not_repeat_a_single_row_or_column() {
        let wide = m(&[&[1, 2, 3, 4], &[5, 6, 7, 8], &[9, 10, 11, 12]]);
        assert_eq!(
            wide.spiral_order(),
            vec![1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7]
        );
        let tall = wide.transpose();
        assert_eq!(
            tall.spiral_order(),
            vec![1, 5, 9, 10, 11, 12, 8, 4, 3, 2, 6, 7]
        );
        assert_eq!(m(&[&[1, 2, 3]]).spiral_order(), vec![1, 2, 3]);
        assert_eq!(m(&[&[1], &[2], &[3]]).spiral_order(), vec![1, 2, 3]);
    }

    #[test]
    fn staircase_search() {
        let a = m(&[&[1, 4, 7, 11], &[2, 5, 8, 12], &[3, 6, 9, 16]]);
        assert_eq!(a.search_sorted(5), Some((1, 1)));
        assert_eq!(a.search_sorted(11), Some((0, 3)));
        assert_eq!(a.search_sorted(3), Some((2, 0)));
        assert_eq!(a.search_sorted(0), None);
        assert_eq!(a.search_sorted(10), None);
        assert_eq!(a.search_sorted(17), None);
        let dupes = m(&[&[1, 2, 2], &[2, 2, 3]]);
        assert_eq!(dupes.search_sorted(2), Some((0, 2)));
    }
}
