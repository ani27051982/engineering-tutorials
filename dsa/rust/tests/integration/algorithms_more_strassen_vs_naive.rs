//! Strassen's seven-product recursion agrees with the schoolbook product on
//! seeded random matrices of every shape up to 9×9 (so padding to 2, 4, 8
//! and 16 is exercised), and matrix products stay associative, which is
//! what makes matrix chain multiplication's reordering legal.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::divideandconquer::strassen::{naive_multiply, strassen, Matrix};
use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;

fn random_matrix(rng: &mut SplitMix64, rows: usize, cols: usize) -> Matrix {
    (0..rows).map(|_| rng.vec(cols, -9, 9)).collect()
}

#[test]
fn more_strassen_equals_naive_multiplication() {
    let mut rng = SplitMix64::new(5);
    for _ in 0..150 {
        let (rows, inner, cols) = (1 + rng.index(9), 1 + rng.index(9), 1 + rng.index(9));
        let a = random_matrix(&mut rng, rows, inner);
        let b = random_matrix(&mut rng, inner, cols);
        assert_eq!(
            strassen(&a, &b),
            naive_multiply(&a, &b),
            "{rows}x{inner} by {inner}x{cols}"
        );
    }
}

#[test]
fn more_every_parenthesisation_gives_the_same_product() {
    let mut rng = SplitMix64::new(6);
    for _ in 0..50 {
        let dims: Vec<usize> = (0..4).map(|_| 1 + rng.index(6)).collect();
        let a = random_matrix(&mut rng, dims[0], dims[1]);
        let b = random_matrix(&mut rng, dims[1], dims[2]);
        let c = random_matrix(&mut rng, dims[2], dims[3]);
        let left = strassen(&strassen(&a, &b).unwrap(), &c).unwrap();
        let right = strassen(&a, &strassen(&b, &c).unwrap()).unwrap();
        assert_eq!(left, right);

        // The cheaper order chosen by matrix_chain is one of the two.
        let dims: Vec<i64> = dims.iter().map(|&d| d as i64).collect();
        let order = matrix_chain(&dims).unwrap().parenthesization;
        assert!(order == "((A1A2)A3)" || order == "(A1(A2A3))", "{order}");
    }
}
