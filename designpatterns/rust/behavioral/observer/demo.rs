//! Runnable demo of the Observer lesson: an `EventBus` delivers each published
//! message to every subscriber of its topic, in subscription order.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example behavioral_observer
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::rc::Rc;

use designpatterns::behavioral::observer::EventBus;

/// Subscribes named observers and a closure, publishes, unsubscribes, and
/// shows a topic with no subscribers and a duplicate subscription.
fn main() {
    println!("== Observer (EventBus) ==");

    let mut bus: EventBus = EventBus::new();
    println!(
        "subscribe(billing, order.created) -> {}",
        bus.subscribe("billing", "order.created")
    );
    println!(
        "subscribe(email, order.created) -> {}",
        bus.subscribe("email", "order.created")
    );
    // Edge case: subscribing twice is refused, so nobody is notified twice.
    println!(
        "subscribe(email, order.created) again -> {}",
        bus.subscribe("email", "order.created")
    );

    // A handler lets the observer run its own code; here it records what it saw.
    let seen = Rc::new(RefCell::new(Vec::new()));
    let log = Rc::clone(&seen);
    bus.subscribe_with("audit", "order.created", move |topic, msg: &String| {
        log.borrow_mut().push(format!("{topic}={msg}"));
    });
    println!(
        "subscribers(order.created) -> {:?}",
        bus.subscribers("order.created")
    );

    println!(
        "publish(order.created, o1) -> {:?}",
        bus.publish("order.created", &"o1".to_string())
    );
    println!("audit handler saw -> {:?}", seen.borrow());

    println!(
        "unsubscribe(email, order.created) -> {}",
        bus.unsubscribe("email", "order.created")
    );
    println!(
        "publish(order.created, o2) -> {:?}",
        bus.publish("order.created", &"o2".to_string())
    );

    // Publishing to a topic nobody listens to delivers nothing (not an error).
    println!(
        "publish(order.cancelled, o3) -> {:?}",
        bus.publish("order.cancelled", &"o3".to_string())
    );
    // Unsubscribing someone who isn't subscribed just returns false.
    println!(
        "unsubscribe(sms, order.created) -> {}",
        bus.unsubscribe("sms", "order.created")
    );
}
