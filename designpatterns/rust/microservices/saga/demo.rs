//! Runnable demo of the Saga lesson: a distributed transaction as a list of
//! local steps, each with a compensation that undoes it if a later step fails.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_saga
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;

use designpatterns::microservices::saga::Saga;

/// Runs an order saga that completes, then the same saga with the payment
/// failing so the stock reservation is compensated, then an empty saga.
fn main() {
    println!("== Saga ==");

    for card_ok in [true, false] {
        // Shared "databases" of the three services, as plain cells.
        let stock = RefCell::new(5);
        let charged = RefCell::new(0u64);
        let shipped = RefCell::new(false);

        let mut saga = Saga::new()
            .step(
                "reserve_stock",
                || {
                    *stock.borrow_mut() -= 1;
                    Ok(())
                },
                || *stock.borrow_mut() += 1,
            )
            .step(
                "charge_card",
                || {
                    if card_ok {
                        *charged.borrow_mut() += 4999;
                        Ok(())
                    } else {
                        Err("card declined".to_string())
                    }
                },
                || *charged.borrow_mut() -= 4999,
            )
            .step(
                "ship",
                || {
                    *shipped.borrow_mut() = true;
                    Ok(())
                },
                || {},
            );
        if card_ok {
            println!("step_names() -> {:?}", saga.step_names());
        }
        let outcome = saga.run();
        drop(saga);
        println!(
            "card ok {card_ok}: run() -> {} failure {:?}",
            outcome.status, outcome.failure
        );
        println!("  log {:?}", outcome.log);
        // After compensation every service is back where it started.
        println!(
            "  stock {}, charged {}, shipped {}",
            stock.borrow(),
            charged.borrow(),
            shipped.borrow()
        );
    }

    // Edge case: a saga with no steps completes trivially.
    let outcome = Saga::new().run();
    println!(
        "Saga::new().run() -> {} log {:?}",
        outcome.status, outcome.log
    );
}
