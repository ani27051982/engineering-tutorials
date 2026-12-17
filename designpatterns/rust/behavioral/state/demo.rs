//! Runnable demo of the State lesson: an `Order` delegates each event to its
//! current state object, which decides the next state or rejects the event.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_state
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::state::{Order, OrderStatus};

/// Walks an order through its happy path, then shows illegal events, an
/// unknown event, cancellation and the undo-only `restore`.
fn main() {
    println!("== State (Order) ==");

    let mut order = Order::new();
    println!("Order::new().status() -> {}", order.status());
    for event in ["pay", "ship", "deliver"] {
        match order.handle(event) {
            Ok(s) => println!("handle({event:?}) -> {s}"),
            Err(e) => println!("handle({event:?}) -> error: {e}"),
        }
    }

    // Error path: a delivered order rejects further events and keeps its state.
    match order.cancel() {
        Ok(s) => println!("cancel() -> unexpected {s}"),
        Err(e) => println!(
            "cancel() on DELIVERED -> error: {e} (status {})",
            order.status()
        ),
    }

    let mut second = Order::new();
    let _ = second.pay();
    // Each state allows only its own transitions: PAID can't skip shipping.
    match second.deliver() {
        Ok(s) => println!("deliver() -> unexpected {s}"),
        Err(e) => println!("pay, then deliver() -> error: {e}"),
    }
    println!("cancel() on PAID -> {:?}", second.cancel());
    match second.handle("refund") {
        Ok(s) => println!("handle(\"refund\") -> unexpected {s}"),
        Err(e) => println!("handle(\"refund\") -> error: {e}"),
    }

    // restore() exists for undo (a memento); it bypasses the rules on purpose.
    second.restore(OrderStatus::New);
    println!(
        "restore(New) -> {}; pay() -> {:?}",
        second.status(),
        second.pay()
    );
}
