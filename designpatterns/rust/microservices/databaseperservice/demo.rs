//! Runnable demo of the Database per Service lesson: the order service never
//! touches the customer table; it asks the customer service through its API.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_databaseperservice
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::databaseperservice::{
    CustomerService, OrderService, SharedCustomerRow, SharedDatabase, SharedDatabaseOrderService,
};

/// Places orders against a credit limit through the customer service's API,
/// cancels one to release credit, shows the errors, and contrasts the
/// shared-database anti-pattern that over-commits credit.
fn main() {
    println!("== Database per Service ==");

    let customers = CustomerService::new();
    let _ = customers.register_customer("c1", 10_000);
    println!(
        "register_customer(c1, limit 10000) -> available {:?}",
        customers.available_credit("c1")
    );

    // The order service gets a handle to the customer *service*, not its table.
    let mut orders = OrderService::new(customers.clone());
    match orders.place_order("o1", "c1", 6_000) {
        Ok(o) => println!(
            "place_order(o1, c1, 6000) -> {} {}",
            o.order_id,
            o.status.as_str()
        ),
        Err(e) => println!("place_order(o1) -> error: {e}"),
    }
    println!(
        "available_credit(c1) -> {:?}",
        customers.available_credit("c1")
    );

    match orders.place_order("o2", "c1", 6_000) {
        Ok(o) => println!("place_order(o2) -> unexpected {}", o.order_id),
        Err(e) => println!("place_order(o2, c1, 6000) -> error: {e}"),
    }
    println!(
        "order_status(o2) -> {:?}",
        orders
            .order_status("o2")
            .map(|s| s.as_str())
            .map_err(|e| e.to_string())
    );

    println!(
        "cancel_order(o1) -> {:?}",
        orders.cancel_order("o1").map_err(|e| e.to_string())
    );
    println!(
        "order_status(o1) -> {:?}",
        orders.order_status("o1").map(|s| s.as_str())
    );
    println!(
        "available_credit(c1) -> {:?}",
        customers.available_credit("c1")
    );
    // Edge case: cancelling twice is refused, so credit is never released twice.
    println!(
        "cancel_order(o1) again -> {:?}",
        orders.cancel_order("o1").map_err(|e| e.to_string())
    );

    // Error paths.
    for (id, customer, amount) in [("o3", "c9", 100), ("o4", "c1", 0)] {
        match orders.place_order(id, customer, amount) {
            Ok(o) => println!(
                "place_order({id}, {customer}, {amount}) -> unexpected {}",
                o.order_id
            ),
            Err(e) => println!("place_order({id}, {customer}, {amount}) -> error: {e}"),
        }
    }

    // The anti-pattern: one shared database. The order service reads the
    // customer table itself and re-implements the credit rule from memory
    // ("amount <= limit"), forgetting existing reservations.
    let mut db = SharedDatabase::new();
    db.customers.insert(
        "c1".to_string(),
        SharedCustomerRow {
            credit_limit_cents: 10_000,
            reserved_cents: 0,
        },
    );
    let svc = SharedDatabaseOrderService;
    for id in ["o1", "o2"] {
        println!(
            "shared db: place_order({id}, c1, 6000) -> {:?}",
            svc.place_order(&mut db, id, "c1", 6_000)
                .map_err(|e| e.to_string())
        );
    }
    println!(
        "shared db: over_committed(c1) -> {} (12000 reserved on a 10000 limit)",
        db.over_committed("c1")
    );
}
