//! Runnable demo of the Strategy lesson: `Checkout` prices an order with a
//! swappable `PricingStrategy`, chosen in code or from config.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_strategy
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;

use designpatterns::behavioral::strategy::{
    strategy_from_config, BulkDiscount, Checkout, PercentageDiscount, RegularPricing,
};

/// Prices the same order under three strategies, then builds strategies from
/// config maps, including a missing parameter and an unknown name.
fn main() {
    println!("== Strategy (Checkout) ==");

    // The context keeps the same code; only the boxed strategy changes.
    let mut checkout = Checkout::new(Box::new(RegularPricing));
    println!(
        "{}: total(1999, 3) -> {}",
        checkout.strategy_name(),
        checkout.total(1999, 3)
    );

    match PercentageDiscount::new(10) {
        Ok(s) => checkout.set_strategy(Box::new(s)),
        Err(e) => println!("PercentageDiscount::new(10) -> error: {e}"),
    }
    println!(
        "{}: total(1999, 3) -> {}",
        checkout.strategy_name(),
        checkout.total(1999, 3)
    );

    checkout.set_strategy(Box::new(BulkDiscount::new(10, 100)));
    println!(
        "{}: total(1999, 3) -> {} (below threshold 10)",
        checkout.strategy_name(),
        checkout.total(1999, 3)
    );
    println!(
        "{}: total(1999, 10) -> {}",
        checkout.strategy_name(),
        checkout.total(1999, 10)
    );

    // Edge case: zero items cost nothing under any strategy.
    println!(
        "{}: total(1999, 0) -> {}",
        checkout.strategy_name(),
        checkout.total(1999, 0)
    );

    // Error path: an invalid percentage is rejected at construction.
    match PercentageDiscount::new(150) {
        Ok(_) => println!("PercentageDiscount::new(150) -> unexpected ok"),
        Err(e) => println!("PercentageDiscount::new(150) -> error: {e}"),
    }

    // Strategies chosen at run time from configuration.
    let configs: [(&str, &[(&str, u64)]); 3] = [
        ("percentage", &[("percent", 25)]),
        ("percentage", &[]),
        ("loyalty", &[]),
    ];
    for (name, pairs) in configs {
        let params: BTreeMap<String, u64> =
            pairs.iter().map(|(k, v)| (k.to_string(), *v)).collect();
        match strategy_from_config(name, &params) {
            Ok(s) => {
                checkout.set_strategy(s);
                println!(
                    "strategy_from_config({name:?}, {params:?}) -> total(1000, 2) = {}",
                    checkout.total(1000, 2)
                );
            }
            Err(e) => println!("strategy_from_config({name:?}, {params:?}) -> error: {e}"),
        }
    }
}
