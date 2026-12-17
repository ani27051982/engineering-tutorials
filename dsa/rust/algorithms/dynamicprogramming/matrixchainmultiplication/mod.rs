//! # Matrix chain multiplication
//!
//! Matrix multiplication is associative, so `A1·A2·A3` can be computed as
//! `(A1·A2)·A3` or `A1·(A2·A3)`, but the number of scalar multiplications
//! differs wildly. Interval DP finds the cheapest order: O(n³) time,
//! O(n²) space, for n matrices.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The cheapest way to multiply a chain of matrices.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MatrixChain {
    /// Minimum number of scalar multiplications.
    pub cost: u64,
    /// The order that achieves it, for example `"((A1A2)A3)"`: matrices are
    /// `A1`, `A2`, ... (1-based) and every product of two or more matrices
    /// is wrapped in exactly one pair of parentheses.
    pub parenthesization: String,
}

/// Why [`matrix_chain`] rejected its input.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MatrixChainError {
    /// Fewer than two dimensions: there is no matrix at all.
    NoMatrices,
    /// `dims[index]` is zero or negative; every side of a matrix must be at
    /// least 1.
    NonPositiveDimension {
        /// Position of the bad entry in `dims`.
        index: usize,
        /// The bad value.
        value: i64,
    },
}

impl fmt::Display for MatrixChainError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            MatrixChainError::NoMatrices => {
                write!(f, "need at least two dimensions (one matrix)")
            }
            MatrixChainError::NonPositiveDimension { index, value } => {
                write!(f, "dims[{index}] = {value} is not a positive dimension")
            }
        }
    }
}

impl std::error::Error for MatrixChainError {}

/// Cheapest parenthesisation of the product `A1·A2·…·An`, where matrix `Ai`
/// (1-based) has shape `dims[i-1] × dims[i]`, so `n = dims.len() - 1`.
///
/// `cost[i][j]` = cheapest way to multiply `Ai..Aj`. A product split after
/// `Ak` costs `cost[i][k] + cost[k+1][j] + dims[i-1]·dims[k]·dims[j]`: the
/// two halves, then one `dims[i-1] × dims[k]` by `dims[k] × dims[j]`
/// product. Chains are filled by increasing length so both halves are ready.
///
/// **Tie-break:** for each sub-chain the *smallest* `k` reaching the minimum
/// wins (scan `k` upwards, replace only on a strictly smaller cost), so the
/// parenthesisation is unique: `[10, 10, 10, 10]` gives `"(A1(A2A3))"`.
///
/// Costs larger than `u64::MAX` saturate (they cannot happen with realistic
/// dimensions, and saturating keeps the function panic-free).
///
/// O(n³) time, O(n²) space.
///
/// # Errors
/// [`MatrixChainError::NoMatrices`] if `dims.len() < 2`;
/// [`MatrixChainError::NonPositiveDimension`] if any entry is `<= 0`.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;
/// let best = matrix_chain(&[10, 30, 5, 60]).unwrap();
/// assert_eq!(best.cost, 4500);
/// assert_eq!(best.parenthesization, "((A1A2)A3)");
/// ```
pub fn matrix_chain(dims: &[i64]) -> Result<MatrixChain, MatrixChainError> {
    if dims.len() < 2 {
        return Err(MatrixChainError::NoMatrices);
    }
    if let Some((index, &value)) = dims.iter().enumerate().find(|(_, &d)| d <= 0) {
        return Err(MatrixChainError::NonPositiveDimension { index, value });
    }
    // Validated positive, so the conversion is lossless.
    let d: Vec<u64> = dims.iter().map(|&x| x.unsigned_abs()).collect();
    let n = d.len() - 1;
    // 1-based tables of size (n + 1) × (n + 1); row/column 0 unused, so the
    // code reads like the maths: matrix Ai has shape d[i-1] × d[i].
    let mut cost = vec![vec![0u64; n + 1]; n + 1];
    let mut split = vec![vec![0usize; n + 1]; n + 1];
    for length in 2..=n {
        for i in 1..=n + 1 - length {
            let j = i + length - 1;
            let mut best = u64::MAX;
            for k in i..j {
                // d[k] is the shared dimension: Ak is d[k-1] × d[k].
                let multiply = d[i - 1].saturating_mul(d[k]).saturating_mul(d[j]);
                let candidate = cost[i][k]
                    .saturating_add(cost[k + 1][j])
                    .saturating_add(multiply);
                // Strictly smaller: keeps the FIRST minimising k on ties.
                if candidate < best || k == i {
                    best = candidate;
                    split[i][j] = k;
                }
            }
            cost[i][j] = best;
        }
    }
    let mut parenthesization = String::new();
    write_order(&split, 1, n, &mut parenthesization);
    Ok(MatrixChain {
        cost: cost[1][n],
        parenthesization,
    })
}

/// Appends the parenthesisation of `Ai..Aj` to `out`, following `split`.
/// Recursion depth is at most n.
fn write_order(split: &[Vec<usize>], i: usize, j: usize, out: &mut String) {
    if i == j {
        out.push_str(&format!("A{i}"));
        return;
    }
    out.push('(');
    write_order(split, i, split[i][j], out);
    write_order(split, split[i][j] + 1, j, out);
    out.push(')');
}

#[cfg(test)]
mod tests {
    use super::*;

    fn order(dims: &[i64]) -> (u64, String) {
        let best = matrix_chain(dims).expect("valid dims");
        (best.cost, best.parenthesization)
    }

    #[test]
    fn classic_three_matrices() {
        assert_eq!(order(&[10, 30, 5, 60]), (4500, "((A1A2)A3)".to_string()));
    }

    #[test]
    fn clrs_six_matrices() {
        assert_eq!(
            order(&[30, 35, 15, 5, 10, 20, 25]),
            (15125, "((A1(A2A3))((A4A5)A6))".to_string())
        );
    }

    #[test]
    fn one_and_two_matrices() {
        assert_eq!(order(&[10, 20]), (0, "A1".to_string()));
        assert_eq!(order(&[10, 20, 30]), (6000, "(A1A2)".to_string()));
    }

    #[test]
    fn ties_take_the_smallest_split() {
        assert_eq!(order(&[10, 10, 10, 10]).1, "(A1(A2A3))");
        assert_eq!(order(&[2, 2, 2, 2, 2]).1, "(A1(A2(A3A4)))");
    }

    #[test]
    fn too_few_dimensions_is_an_error() {
        assert_eq!(matrix_chain(&[]), Err(MatrixChainError::NoMatrices));
        assert_eq!(matrix_chain(&[5]), Err(MatrixChainError::NoMatrices));
    }

    #[test]
    fn non_positive_dimension_is_an_error() {
        assert_eq!(
            matrix_chain(&[10, 0, 5]),
            Err(MatrixChainError::NonPositiveDimension { index: 1, value: 0 })
        );
        assert!(matrix_chain(&[-1, 2]).is_err());
    }

    #[test]
    fn error_messages() {
        assert!(MatrixChainError::NoMatrices.to_string().contains("two"));
        let e = MatrixChainError::NonPositiveDimension {
            index: 2,
            value: -3,
        };
        assert_eq!(e.to_string(), "dims[2] = -3 is not a positive dimension");
    }
}
