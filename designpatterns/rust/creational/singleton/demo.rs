//! Runnable demo of the Singleton lesson: one `AppConfig` for the whole process.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example creational_singleton
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::sync::Arc;

use designpatterns::creational::singleton::AppConfig;

/// Fetches the global config twice, changes a setting through one handle and
/// reads it back through the other, then shows that the constructor ran once.
fn main() {
    println!("== Singleton (AppConfig) ==");

    let first = AppConfig::global();
    println!(
        "global().get(\"log.level\") -> {:?}",
        first.get("log.level")
    );

    // A second call must hand back the same instance, not build a new one.
    let second = AppConfig::global();
    println!(
        "Arc::ptr_eq(first, second) -> {}",
        Arc::ptr_eq(&first, &second)
    );

    // Because both handles point at one object, a write through one is
    // visible through the other: this is the "global state" cost.
    first.set("log.level", "debug");
    println!(
        "first.set(\"log.level\", \"debug\"); second.get -> {:?}",
        second.get("log.level")
    );

    println!("entries() -> {:?}", second.entries());

    // Edge case: a key that was never set is simply absent.
    println!("get(\"missing.key\") -> {:?}", second.get("missing.key"));

    // The constructor ran once however many times global() was called.
    let _third = AppConfig::global();
    println!(
        "creation_count() after 3 global() calls -> {}",
        AppConfig::creation_count()
    );
}
