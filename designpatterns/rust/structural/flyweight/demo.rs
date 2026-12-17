//! Runnable demo of the Flyweight lesson: thousands of trees share a few
//! immutable `TreeType` objects, so only coordinates are stored per tree.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_flyweight
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::flyweight::Forest;

/// Plants many trees of two kinds, shows the shared types and the memory
/// saved, and the error for a blank field.
fn main() {
    println!("== Flyweight (Forest) ==");

    let mut forest = Forest::new();
    for x in 0..1000 {
        // Same name/colour/texture -> the factory hands back the same Rc.
        if let Err(e) = forest.plant_tree(x, 0, "Oak", "green", "rough") {
            println!("plant_tree -> error: {e}");
            return;
        }
    }
    for y in 0..3 {
        let _ = forest.plant_tree(0, y + 1, "Pine", "dark green", "needles");
    }
    println!("plant 1000 Oaks and 3 Pines");
    println!("tree_count() -> {}", forest.tree_count());
    println!("type_count() -> {}", forest.type_count());
    let drawn = forest.draw();
    println!("draw()[0] -> {}", drawn[0]);
    println!("draw()[1000] -> {}", drawn[1000]);

    let est = forest.memory_estimate();
    println!(
        "memory_estimate() -> with {} bytes, without {} bytes, saved {}",
        est.with_flyweight, est.without_flyweight, est.saved
    );

    // Two separate lookups give pointer-equal flyweights.
    let factory = forest.factory();
    if let (Ok(a), Ok(b)) = (
        factory.get_tree_type("Oak", "green", "rough"),
        factory.get_tree_type("Oak", "green", "rough"),
    ) {
        println!(
            "get_tree_type(Oak) twice -> same object: {}",
            std::rc::Rc::ptr_eq(&a, &b)
        );
    }

    // Edge case: an empty forest saves nothing.
    println!(
        "Forest::new().memory_estimate().saved -> {}",
        Forest::new().memory_estimate().saved
    );

    // Error path: a flyweight with a blank field is rejected.
    match forest.plant_tree(5, 5, "Birch", "  ", "smooth") {
        Ok(t) => println!("plant_tree(blank colour) -> unexpected {}", t.draw()),
        Err(e) => println!("plant_tree(\"Birch\", \"  \", \"smooth\") -> error: {e}"),
    }
}
