//! Runnable demo of the Decorator lesson: add-ons wrap a `Beverage` and each
//! adds its own price and description on top of the drink inside.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_decorator
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::decorator::{order, Beverage, Espresso, Milk, Whip};

/// Wraps an espresso by hand, then orders drinks by menu key, and shows the
/// error for an unknown base and an unknown add-on.
fn main() {
    println!("== Decorator (Beverage) ==");

    // Decorators nest: Whip(Milk(Espresso)). Each layer only knows `inner`.
    let by_hand = Whip::new(Box::new(Milk::new(Box::new(Espresso))));
    println!(
        "Whip(Milk(Espresso)) -> {:?} {} cents",
        by_hand.description(),
        by_hand.cost_cents()
    );

    let orders: [(&str, &[&str]); 4] = [
        ("espresso", &[]),
        ("espresso", &["milk", "whip"]),
        // The same add-on twice is allowed: two layers, charged twice.
        ("house_blend", &["sugar", "sugar", "milk"]),
        ("latte", &["milk"]),
    ];
    for (base, addons) in orders {
        match order(base, addons) {
            Ok(drink) => println!(
                "order({base:?}, {addons:?}) -> {:?} {} cents",
                drink.description(),
                drink.cost_cents()
            ),
            Err(e) => println!("order({base:?}, {addons:?}) -> error: {e}"),
        }
    }
    match order("espresso", &["caramel"]) {
        Ok(d) => println!(
            "order(\"espresso\", [\"caramel\"]) -> unexpected {}",
            d.description()
        ),
        Err(e) => println!("order(\"espresso\", [\"caramel\"]) -> error: {e}"),
    }
}
