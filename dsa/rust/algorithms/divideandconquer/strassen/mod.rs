//! # Strassen matrix multiplication
//!
//! Multiplying two n×n matrices the schoolbook way takes n³ scalar
//! multiplications. Splitting each matrix into four quadrants needs eight
//! quadrant products, which is still n³; Strassen (1969) found a way with
//! **seven**, giving O(n^log₂7) ≈ O(n^2.81).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// An integer matrix as a list of rows.
pub type Matrix = Vec<Vec<i64>>;

/// Why [`strassen`] or [`naive_multiply`] rejected its operands.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StrassenError {
    /// An operand has no rows or an empty first row. `operand` is `'a'` or `'b'`.
    Empty {
        /// Which operand.
        operand: char,
    },
    /// An operand's rows do not all have the same length.
    Ragged {
        /// Which operand.
        operand: char,
    },
    /// `cols(a) != rows(b)`, so the product is undefined.
    InnerDimensionMismatch {
        /// Columns of `a`.
        a_cols: usize,
        /// Rows of `b`.
        b_rows: usize,
    },
}

impl fmt::Display for StrassenError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Empty { operand } => write!(f, "matrix {operand} is empty"),
            Self::Ragged { operand } => write!(f, "matrix {operand} has rows of different lengths"),
            Self::InnerDimensionMismatch { a_cols, b_rows } => {
                write!(f, "a has {a_cols} columns but b has {b_rows} rows")
            }
        }
    }
}

impl std::error::Error for StrassenError {}

/// The product `a × b` (shape rows(a) × cols(b)) computed with Strassen's
/// seven products.
///
/// 1. Pad both operands with zeros to `s × s`, where `s` is the smallest
///    power of two `>=` every dimension, so every split is even.
/// 2. Split into quadrants `A11, A12, A21, A22` (and the same for `B`) and
///    form
///    * `M1 = (A11 + A22)(B11 + B22)`, `M2 = (A21 + A22) B11`,
///    * `M3 = A11 (B12 − B22)`, `M4 = A22 (B21 − B11)`,
///    * `M5 = (A11 + A12) B22`, `M6 = (A21 − A11)(B11 + B12)`,
///    * `M7 = (A12 − A22)(B21 + B22)`,
///
///    each by recursion, down to 1×1 (no cut-over to the naive product, to
///    keep the lesson pure; real code switches below about 64×64).
/// 3. Combine: `C11 = M1 + M4 − M5 + M7`, `C12 = M3 + M5`,
///    `C21 = M2 + M4`, `C22 = M1 − M2 + M3 + M6`.
/// 4. Cut the padding off: keep rows(a) × cols(b). Forgetting this returns
///    zero rows and columns that are not part of the product.
///
/// Arithmetic is **wrapping** `i64`: intermediate sums such as
/// `A11 + A22` may overflow, but wrapping arithmetic is exact modulo 2⁶⁴,
/// so every entry whose true value fits in `i64` comes out exact, and
/// nothing panics.
///
/// O(s^2.81) time, O(s²) extra space, recursion depth log₂ s.
///
/// # Errors
/// [`StrassenError`] for an empty or ragged operand (`a` checked first) or
/// `cols(a) != rows(b)`.
///
/// ```
/// use dsa::algorithms::divideandconquer::strassen::strassen;
/// let a = vec![vec![1, 2], vec![3, 4]];
/// let b = vec![vec![5, 6], vec![7, 8]];
/// assert_eq!(strassen(&a, &b), Ok(vec![vec![19, 22], vec![43, 50]]));
/// ```
pub fn strassen(a: &[Vec<i64>], b: &[Vec<i64>]) -> Result<Matrix, StrassenError> {
    let (rows, inner, cols) = check_shapes(a, b)?;
    let size = rows.max(inner).max(cols).next_power_of_two();
    let product = multiply(&Square::padded(a, size), &Square::padded(b, size));
    Ok((0..rows)
        .map(|r| (0..cols).map(|c| product.get(r, c)).collect())
        .collect())
}

/// The schoolbook product `a × b`: `c[i][j] = Σₖ a[i][k] · b[k][j]`, the
/// baseline that Strassen improves on (and the usual cut-over for small
/// blocks). Wrapping arithmetic, like [`strassen`].
///
/// O(rows · inner · cols) time.
///
/// # Errors
/// The same as [`strassen`].
///
/// ```
/// use dsa::algorithms::divideandconquer::strassen::naive_multiply;
/// assert_eq!(naive_multiply(&[vec![1, 2]], &[vec![3], vec![4]]), Ok(vec![vec![11]]));
/// ```
pub fn naive_multiply(a: &[Vec<i64>], b: &[Vec<i64>]) -> Result<Matrix, StrassenError> {
    let (rows, inner, cols) = check_shapes(a, b)?;
    Ok((0..rows)
        .map(|i| {
            (0..cols)
                .map(|j| {
                    (0..inner).fold(0i64, |sum, k| {
                        sum.wrapping_add(a[i][k].wrapping_mul(b[k][j]))
                    })
                })
                .collect()
        })
        .collect())
}

/// Validates both operands and returns `(rows(a), cols(a) = rows(b), cols(b))`.
fn check_shapes(a: &[Vec<i64>], b: &[Vec<i64>]) -> Result<(usize, usize, usize), StrassenError> {
    for (operand, m) in [('a', a), ('b', b)] {
        let width = m.first().map_or(0, Vec::len);
        if width == 0 {
            return Err(StrassenError::Empty { operand });
        }
        if m.iter().any(|row| row.len() != width) {
            return Err(StrassenError::Ragged { operand });
        }
    }
    if a[0].len() != b.len() {
        return Err(StrassenError::InnerDimensionMismatch {
            a_cols: a[0].len(),
            b_rows: b.len(),
        });
    }
    Ok((a.len(), b.len(), b[0].len()))
}

/// A square matrix stored row-major in one `Vec` (cheaper to slice into
/// quadrants than `Vec<Vec<_>>`).
#[derive(Clone)]
struct Square {
    n: usize,
    cells: Vec<i64>,
}

impl Square {
    fn zeros(n: usize) -> Self {
        Square {
            n,
            cells: vec![0; n * n],
        }
    }

    /// `m` copied into the top-left corner of an `n × n` zero matrix.
    fn padded(m: &[Vec<i64>], n: usize) -> Self {
        let mut square = Square::zeros(n);
        for (r, row) in m.iter().enumerate() {
            square.cells[r * n..r * n + row.len()].copy_from_slice(row);
        }
        square
    }

    fn get(&self, r: usize, c: usize) -> i64 {
        self.cells[r * self.n + c]
    }

    /// Quadrant `(qr, qc)`, each 0 or 1, of size n/2.
    fn quadrant(&self, qr: usize, qc: usize) -> Square {
        let h = self.n / 2;
        let mut q = Square::zeros(h);
        for r in 0..h {
            let start = (qr * h + r) * self.n + qc * h;
            q.cells[r * h..(r + 1) * h].copy_from_slice(&self.cells[start..start + h]);
        }
        q
    }

    fn zip(&self, other: &Square, op: fn(i64, i64) -> i64) -> Square {
        Square {
            n: self.n,
            cells: self
                .cells
                .iter()
                .zip(&other.cells)
                .map(|(&x, &y)| op(x, y))
                .collect(),
        }
    }

    fn add(&self, other: &Square) -> Square {
        self.zip(other, i64::wrapping_add)
    }

    fn sub(&self, other: &Square) -> Square {
        self.zip(other, i64::wrapping_sub)
    }

    /// Joins four h×h quadrants into one 2h×2h matrix.
    fn join(c11: &Square, c12: &Square, c21: &Square, c22: &Square) -> Square {
        let h = c11.n;
        let mut out = Square::zeros(2 * h);
        for (q, (qr, qc)) in [(c11, (0, 0)), (c12, (0, 1)), (c21, (1, 0)), (c22, (1, 1))] {
            for r in 0..h {
                let start = (qr * h + r) * out.n + qc * h;
                out.cells[start..start + h].copy_from_slice(&q.cells[r * h..(r + 1) * h]);
            }
        }
        out
    }
}

/// Strassen's recursion on two `n × n` matrices, `n` a power of two.
fn multiply(x: &Square, y: &Square) -> Square {
    if x.n == 1 {
        return Square {
            n: 1,
            cells: vec![x.cells[0].wrapping_mul(y.cells[0])],
        };
    }
    let (a11, a12, a21, a22) = (
        x.quadrant(0, 0),
        x.quadrant(0, 1),
        x.quadrant(1, 0),
        x.quadrant(1, 1),
    );
    let (b11, b12, b21, b22) = (
        y.quadrant(0, 0),
        y.quadrant(0, 1),
        y.quadrant(1, 0),
        y.quadrant(1, 1),
    );
    let m1 = multiply(&a11.add(&a22), &b11.add(&b22));
    let m2 = multiply(&a21.add(&a22), &b11);
    let m3 = multiply(&a11, &b12.sub(&b22));
    let m4 = multiply(&a22, &b21.sub(&b11));
    let m5 = multiply(&a11.add(&a12), &b22);
    let m6 = multiply(&a21.sub(&a11), &b11.add(&b12));
    let m7 = multiply(&a12.sub(&a22), &b21.add(&b22));
    let c11 = m1.add(&m4).sub(&m5).add(&m7);
    let c12 = m3.add(&m5);
    let c21 = m2.add(&m4);
    let c22 = m1.sub(&m2).add(&m3).add(&m6);
    Square::join(&c11, &c12, &c21, &c22)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn two_by_two() {
        let a = vec![vec![1, 2], vec![3, 4]];
        let b = vec![vec![5, 6], vec![7, 8]];
        assert_eq!(strassen(&a, &b), Ok(vec![vec![19, 22], vec![43, 50]]));
    }

    #[test]
    fn one_by_one() {
        assert_eq!(strassen(&[vec![3]], &[vec![-4]]), Ok(vec![vec![-12]]));
    }

    #[test]
    fn three_by_three_is_padded_and_cut_back() {
        let a = vec![vec![1, 2, 3], vec![4, 5, 6], vec![7, 8, 9]];
        let identity = vec![vec![1, 0, 0], vec![0, 1, 0], vec![0, 0, 1]];
        assert_eq!(strassen(&a, &identity), Ok(a.clone()));
        assert_eq!(strassen(&a, &a), naive_multiply(&a, &a));
    }

    #[test]
    fn rectangular_operands() {
        let a = vec![vec![1, 2, 3]]; // 1x3
        let b = vec![vec![4, 5], vec![6, 7], vec![8, 9]]; // 3x2
        assert_eq!(strassen(&a, &b), Ok(vec![vec![40, 46]]));
        let column = vec![vec![1], vec![2]]; // 2x1
        let row = vec![vec![3, 4, 5]]; // 1x3
        assert_eq!(
            strassen(&column, &row),
            Ok(vec![vec![3, 4, 5], vec![6, 8, 10]])
        );
    }

    #[test]
    fn agrees_with_naive_on_a_5x7_by_7x6() {
        let a: Matrix = (0..5)
            .map(|i| (0..7).map(|j| (i * 7 + j) % 11 - 5).collect())
            .collect();
        let b: Matrix = (0..7)
            .map(|i| (0..6).map(|j| (i * 3 + j * 5) % 13 - 6).collect())
            .collect();
        assert_eq!(strassen(&a, &b), naive_multiply(&a, &b));
    }

    #[test]
    fn wrapping_intermediates_still_give_exact_results() {
        // A11 + A22 overflows i64, but the true product fits.
        let a = vec![vec![i64::MAX, 0], vec![0, 1]];
        let b = vec![vec![1, 0], vec![0, 1]];
        assert_eq!(strassen(&a, &b), Ok(a.clone()));
    }

    #[test]
    fn errors() {
        assert_eq!(
            strassen(&[], &[vec![1]]),
            Err(StrassenError::Empty { operand: 'a' })
        );
        assert_eq!(
            strassen(&[vec![1]], &[vec![]]),
            Err(StrassenError::Empty { operand: 'b' })
        );
        assert_eq!(
            strassen(&[vec![1, 2], vec![3]], &[vec![1], vec![2]]),
            Err(StrassenError::Ragged { operand: 'a' })
        );
        assert_eq!(
            strassen(&[vec![1, 2]], &[vec![1, 2]]),
            Err(StrassenError::InnerDimensionMismatch {
                a_cols: 2,
                b_rows: 1
            })
        );
        assert_eq!(
            StrassenError::InnerDimensionMismatch {
                a_cols: 2,
                b_rows: 1
            }
            .to_string(),
            "a has 2 columns but b has 1 rows"
        );
    }
}
