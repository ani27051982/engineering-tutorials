//! Runnable demo of the Transactional Outbox lesson: the order and its event
//! are written in one transaction; a relay publishes pending events later.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_outbox
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;

use designpatterns::microservices::outbox::{
    IdempotentConsumer, OrderRecord, OutboxEvent, OutboxRelay, OutboxStore, PublishError,
};

/// Places orders, shows that a failed event write rolls back the order too,
/// relays through a broker that fails once, and redelivers a duplicate that
/// the consumer ignores.
fn main() {
    println!("== Transactional Outbox ==");

    let mut store = OutboxStore::new();
    println!(
        "place_order(o1) -> event {:?}",
        store.place_order(OrderRecord::new("o1", "ann", 1_000))
    );
    println!(
        "place_order(o2) -> event {:?}",
        store.place_order(OrderRecord::new("o2", "bob", 2_500))
    );

    // Atomicity: if the event can't be written, the order isn't either.
    store.set_fail_event_writes(true);
    match store.place_order(OrderRecord::new("o3", "cy", 700)) {
        Ok(id) => println!("place_order(o3) -> unexpected event {id}"),
        Err(e) => println!("place_order(o3) with event writes failing -> error: {e}"),
    }
    store.set_fail_event_writes(false);
    println!(
        "orders {}, events {}, order(o3) -> {:?}",
        store.order_count(),
        store.event_count(),
        store.order("o3")
    );
    // Error path: duplicate order id.
    match store.place_order(OrderRecord::new("o1", "ann", 1)) {
        Ok(id) => println!("place_order(o1) again -> unexpected {id}"),
        Err(e) => println!("place_order(o1) again -> error: {e}"),
    }

    let mut relay = OutboxRelay::new();
    let mut consumer = IdempotentConsumer::new();
    // A Cell lets the demo flip the broker on while the publisher closure exists.
    let broker_up = Cell::new(false);
    let mut publisher = |e: &OutboxEvent| -> Result<(), PublishError> {
        if broker_up.get() {
            consumer.handle(e);
            Ok(())
        } else {
            Err(PublishError("broker unreachable".to_string()))
        }
    };

    // The broker is down: nothing is lost, the events stay pending.
    let report = relay.run_once(&mut store, &mut publisher);
    println!(
        "relay run 1 (broker down) -> published {:?}, failed {:?}",
        report.published,
        report.failed.map(|(id, e)| format!("{id}: {e}"))
    );
    println!("  pending events -> {}", store.pending_events().len());

    broker_up.set(true);
    let report = relay.run_once(&mut store, &mut publisher);
    println!(
        "relay run 2 (broker up) -> published {:?}",
        report.published
    );
    // Edge case: nothing pending means nothing to do.
    let report = relay.run_once(&mut store, &mut publisher);
    println!(
        "relay run 3 (nothing pending) -> published {:?}",
        report.published
    );
    println!(
        "relay total_published -> {}, event 1 status {:?}",
        relay.total_published(),
        store.event_status(1)
    );

    // At-least-once delivery means duplicates; the consumer must ignore them.
    let first = consumer.processed()[0].clone();
    println!(
        "consumer.handle({first}) again -> {}",
        consumer.handle(&first)
    );
    println!(
        "consumer processed {}, duplicates {}",
        consumer.processed().len(),
        consumer.duplicates()
    );
}
