//! Runnable demo of the Publish-Subscribe lesson: a broker keeps one copy of
//! each message per matching subscription and redelivers until acked.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_pubsub
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::pubsub::{
    topic_matches, ManualClock, Message, PubSubBroker, PubSubError,
};

/// Subscribes with an exact topic and a wildcard, publishes, polls, lets a
/// message's visibility timeout pass, acks, and shows the error paths.
fn main() {
    println!("== Publish-Subscribe (PubSubBroker) ==");

    println!(
        "topic_matches(\"orders.*\", \"orders.created\") -> {}",
        topic_matches("orders.*", "orders.created")
    );
    // A wildcard stands for exactly one segment.
    println!(
        "topic_matches(\"orders.*\", \"orders.created.eu\") -> {}",
        topic_matches("orders.*", "orders.created.eu")
    );

    let clock = ManualClock::new(0);
    let mut broker = match PubSubBroker::new(1_000, clock.clone()) {
        Ok(b) => b,
        Err(e) => {
            println!("PubSubBroker::new -> error: {e}");
            return;
        }
    };
    let _ = broker.subscribe("billing", "orders.*");
    let _ = broker.subscribe("email", "orders.created");

    let id = broker.publish("orders.created", "o-1").unwrap_or_default();
    let _ = broker.publish("orders.shipped", "o-1");
    println!("publish orders.created -> {id:?}; publish orders.shipped");
    println!(
        "pending: billing {:?}, email {:?}",
        broker.pending_count("billing"),
        broker.pending_count("email")
    );

    let show = |label: &str, r: Result<Vec<Message>, PubSubError>| match r {
        Ok(msgs) => println!(
            "{label} -> {:?}",
            msgs.iter()
                .map(|m| format!("{} {} {} attempt {}", m.id, m.topic, m.payload, m.attempt))
                .collect::<Vec<_>>()
        ),
        Err(e) => println!("{label} -> error: {e}"),
    };
    show("poll(billing, 10)", broker.poll("billing", 10));
    // Polled but unacked messages are invisible until the timeout passes...
    show(
        "poll(billing, 10) again at once",
        broker.poll("billing", 10),
    );
    // ...and then come back with attempt 2 (at-least-once delivery).
    clock.advance(1_000);
    show(
        "advance 1000 ms; poll(billing, 1)",
        broker.poll("billing", 1),
    );

    println!("ack(billing, {id}) -> {:?}", broker.ack("billing", &id));
    // Each subscription has its own copy: email's is untouched by billing's ack.
    show("poll(email, 10)", broker.poll("email", 10));
    println!(
        "ack(email, {id}) twice -> {:?}, {:?}",
        broker.ack("email", &id),
        broker.ack("email", &id)
    );

    // Error paths.
    show("poll(audit, 1)", broker.poll("audit", 1));
    println!(
        "subscribe(billing) again -> {:?}",
        broker
            .subscribe("billing", "orders.*")
            .map_err(|e| e.to_string())
    );
    println!(
        "publish(\"\") -> {:?}",
        broker.publish("", "x").map_err(|e| e.to_string())
    );
}
