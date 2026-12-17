//! # Matrix demo
//!
//! A runnable tour of [`Matrix`]: building from rows, shape, transpose,
//! clockwise rotation, spiral order, addition and multiplication, the
//! staircase search in a sorted matrix, and the error paths for ragged rows
//! and incompatible shapes.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example matrix
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::matrix::Matrix;

/// Builds a 2×3 matrix and a sorted 3×3 matrix and prints one line per
/// operation.
fn main() {
    println!("== Matrix ==");
    let a = Matrix::from_rows(&[vec![1, 2, 3], vec![4, 5, 6]]).expect("rectangular rows");
    println!("from_rows [[1, 2, 3], [4, 5, 6]] -> shape {:?}", a.shape());
    println!(
        "get(1, 2) -> {:?}, get(5, 5) -> {:?}",
        a.get(1, 2),
        a.get(5, 5)
    );
    println!("transpose -> {:?}", a.transpose().to_rows());
    println!("rotate_clockwise -> {:?}", a.rotate_clockwise().to_rows());
    println!("spiral_order -> {:?}", a.spiral_order());
    println!("add(self) -> {:?}", a.add(&a).map(|m| m.to_rows()));
    // (2×3)·(3×2) is 2×2: the inner dimensions (3 and 3) must agree.
    println!(
        "multiply(transpose) -> {:?}",
        a.multiply(&a.transpose()).map(|m| m.to_rows())
    );

    // Rows and columns both ascending: the staircase walk is O(rows + cols).
    let sorted = Matrix::from_rows(&[vec![1, 4, 7], vec![2, 5, 8], vec![3, 6, 9]])
        .expect("rectangular rows");
    println!(
        "sorted [[1, 4, 7], [2, 5, 8], [3, 6, 9]] search_sorted(6) -> {:?}",
        sorted.search_sorted(6)
    );
    println!("search_sorted(10) -> {:?}", sorted.search_sorted(10));

    // Error paths: ragged rows and a product whose inner dimensions differ.
    match Matrix::from_rows(&[vec![1, 2], vec![3]]) {
        Ok(m) => println!("from_rows [[1, 2], [3]] -> {:?}", m.to_rows()),
        Err(e) => println!("from_rows [[1, 2], [3]] -> error: {e}"),
    }
    match a.multiply(&a) {
        Ok(m) => println!("(2x3).multiply(2x3) -> {:?}", m.to_rows()),
        Err(e) => println!("(2x3).multiply(2x3) -> error: {e}"),
    }
}
