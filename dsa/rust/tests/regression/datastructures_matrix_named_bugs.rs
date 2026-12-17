//! Named regressions for the matrix lesson.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::matrix::{Matrix, MatrixError};

fn matrix(rows: &[&[i64]]) -> Matrix {
    let rows: Vec<Vec<i64>> = rows.iter().map(|r| r.to_vec()).collect();
    Matrix::from_rows(&rows).unwrap()
}

#[test]
fn spiral_single_row_or_column_not_repeated() {
    // Bug: walking the bottom row / left column of a one-row or one-column
    // ring a second time repeats the middle values.
    let three_by_four = matrix(&[&[1, 2, 3, 4], &[5, 6, 7, 8], &[9, 10, 11, 12]]);
    assert_eq!(
        three_by_four.spiral_order(),
        vec![1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7]
    );
    let four_by_three = matrix(&[&[1, 2, 3], &[4, 5, 6], &[7, 8, 9], &[10, 11, 12]]);
    assert_eq!(
        four_by_three.spiral_order(),
        vec![1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8]
    );
}

#[test]
fn rotate_clockwise_rectangular_swaps_dimensions() {
    // Bug: rotating in place assumes a square and loses or misplaces values.
    let a = matrix(&[&[1, 2, 3], &[4, 5, 6]]);
    let rotated = a.rotate_clockwise();
    assert_eq!(rotated.shape(), (3, 2));
    assert_eq!(rotated.to_rows(), vec![vec![4, 1], vec![5, 2], vec![6, 3]]);
}

#[test]
fn multiply_checks_inner_dimensions() {
    // Bug: checking that the shapes are equal instead of cols(a) == rows(b)
    // accepts 2x3 * 2x3 and rejects 2x3 * 3x2.
    let a = matrix(&[&[1, 2, 3], &[4, 5, 6]]);
    assert_eq!(
        a.multiply(&a),
        Err(MatrixError::InnerDimensionMismatch {
            left_cols: 3,
            right_rows: 2
        })
    );
    assert_eq!(a.multiply(&a.transpose()).unwrap().shape(), (2, 2));
}
