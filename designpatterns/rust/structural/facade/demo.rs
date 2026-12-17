//! Runnable demo of the Facade lesson: `OrderFacade::place_order` hides the
//! inventory, payment and shipping steps behind one call.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_facade
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::facade::{Inventory, OrderFacade, Payment, Shipping};

/// Places a good order, then orders that fail at each subsystem, and shows
/// that a failed payment leaves the stock where it was.
fn main() {
    println!("== Facade (OrderFacade) ==");

    let mut shop = OrderFacade::new(Inventory::new(), Payment::new(), Shipping::new());
    shop.inventory_mut().restock("BOOK", 5);
    shop.payment_mut().set_balance("ann", 10_000);
    shop.payment_mut().set_balance("bob", 1_000);
    println!("restock BOOK 5; balances ann 10000, bob 1000");

    match shop.place_order("ann", "BOOK", 2, 1_500, "1 Main St") {
        Ok(r) => println!(
            "place_order(ann, BOOK x2 @1500) -> order {} total {} payment {} tracking {}",
            r.order_id, r.total_cents, r.payment_id, r.tracking_number
        ),
        Err(e) => println!("place_order(ann) -> error: {e}"),
    }
    println!(
        "  stock BOOK {}, ann balance {}, shipments {}",
        shop.inventory().available("BOOK"),
        shop.payment().balance("ann"),
        shop.shipping().shipment_count()
    );

    // Error paths: each subsystem's failure comes back through the facade.
    let attempts = [
        ("ann", "BOOK", 0, "quantity 0"),
        ("ann", "PEN", 1, "unknown sku"),
        ("ann", "BOOK", 9, "too many"),
        ("bob", "BOOK", 1, "bob can't pay"),
    ];
    for (customer, sku, qty, label) in attempts {
        match shop.place_order(customer, sku, qty, 1_500, "2 Side St") {
            Ok(r) => println!("place_order({label}) -> unexpected {}", r.order_id),
            Err(e) => println!("place_order({label}) -> error: {e}"),
        }
    }
    // The facade released bob's reservation when payment failed.
    println!(
        "  stock BOOK after failures -> {}",
        shop.inventory().available("BOOK")
    );
}
