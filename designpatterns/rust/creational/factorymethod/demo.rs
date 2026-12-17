//! Runnable demo of the Factory Method lesson: `NotificationFactory` picks a
//! `Notifier` by channel name so callers never name a concrete type.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example creational_factorymethod
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::creational::factorymethod::{NotificationFactory, Notifier};

/// A channel added from outside the lesson, to show the factory is open for
/// extension without editing it.
struct SlackNotifier;

impl Notifier for SlackNotifier {
    fn channel(&self) -> &'static str {
        "slack"
    }

    fn send(&self, to: &str, message: &str) -> String {
        format!("[SLACK] to={to} message={message}")
    }
}

/// Creates each built-in notifier, registers a new channel, and shows the
/// error for an unknown channel.
fn main() {
    println!("== Factory Method (NotificationFactory) ==");

    let mut factory = NotificationFactory::new();
    println!("channels() -> {:?}", factory.channels());

    for channel in ["email", "sms", "push"] {
        match factory.create(channel) {
            Ok(notifier) => println!(
                "create({channel:?}).send(\"ana\", \"hi\") -> {}",
                notifier.send("ana", "hi")
            ),
            Err(e) => println!("create({channel:?}) -> error: {e}"),
        }
    }

    // Lookup is case- and whitespace-insensitive, so config values like
    // " SMS " still resolve.
    match factory.create(" SMS ") {
        Ok(n) => println!("create(\" SMS \").channel() -> {}", n.channel()),
        Err(e) => println!("create(\" SMS \") -> error: {e}"),
    }

    // New channels are registered, not hard-coded into the factory.
    factory.register("slack", || Box::new(SlackNotifier));
    println!(
        "register(\"slack\"); channels() -> {:?}",
        factory.channels()
    );
    if let Ok(n) = factory.create("slack") {
        println!(
            "create(\"slack\").send(\"#ops\", \"deployed\") -> {}",
            n.send("#ops", "deployed")
        );
    }

    // Error path: an unknown channel is an Err, not a panic.
    match factory.create("fax") {
        Ok(n) => println!("create(\"fax\") -> unexpected {}", n.channel()),
        Err(e) => println!("create(\"fax\") -> error: {e}"),
    }
}
