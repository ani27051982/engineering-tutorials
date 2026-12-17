//! Runnable demo of the Bulkhead lesson: each dependency gets its own small
//! pool of slots and queue, so one slow dependency can't starve the others.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_bulkhead
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::bulkhead::{Bulkhead, BulkheadRegistry};

/// Fills a 1-slot/1-queue bulkhead, rejects the overflow, hands the slot to
/// the queued call on release, runs work through another pool, and shows the
/// error paths.
fn main() {
    println!("== Bulkhead ==");

    let mut registry = BulkheadRegistry::new();
    let _ = registry.register("payments", 1, 1);
    let _ = registry.register("catalog", 2, 0);
    println!(
        "register payments (1 slot, queue 1), catalog (2 slots, queue 0) -> names {:?}",
        registry.names()
    );

    if let Ok(payments) = registry.get_mut("payments") {
        for id in ["p1", "p2", "p3"] {
            match payments.acquire(id) {
                Ok(a) => println!("payments.acquire({id}) -> {a}"),
                Err(e) => println!("payments.acquire({id}) -> error: {e}"),
            }
        }
        println!(
            "payments active {}, queued {}, rejected {}, saturated {}",
            payments.active_count(),
            payments.queued_count(),
            payments.rejected_count(),
            payments.is_saturated()
        );
        // Releasing a slot promotes the oldest queued call (FIFO).
        println!(
            "payments.release(p1) -> promoted {:?}",
            payments.release("p1")
        );
        // Error path: releasing a call that isn't running.
        match payments.release("p1") {
            Ok(p) => println!("payments.release(p1) again -> unexpected {p:?}"),
            Err(e) => println!("payments.release(p1) again -> error: {e}"),
        }
    }

    // Payments being full does not affect catalog: that is the point.
    if let Ok(catalog) = registry.get_mut("catalog") {
        let page = catalog.execute(|| Ok::<_, String>("page for sku-1".to_string()));
        println!("catalog.execute(fetch page) -> {page:?}");
        let failed = catalog.execute(|| Err::<String, _>("catalog 503".to_string()));
        // The outer Ok means "admitted"; the inner Err is the call's own error.
        println!(
            "catalog.execute(failing call) -> {failed:?}, active after {}",
            catalog.active_count()
        );
    }

    // Edge case: a bulkhead with no queue rejects as soon as it is full.
    if let Ok(mut tiny) = Bulkhead::new("tiny", 1, 0) {
        let _ = tiny.acquire("a");
        println!(
            "tiny(1, 0): acquire(a), acquire(b) -> {:?}",
            tiny.acquire("b")
        );
        println!(
            "tiny.execute while full -> {:?}",
            tiny.execute(|| Ok::<_, String>(1))
                .map_err(|e| e.to_string())
        );
    }

    match Bulkhead::new("bad", 0, 0) {
        Ok(_) => println!("Bulkhead::new(0 slots) -> unexpected ok"),
        Err(e) => println!("Bulkhead::new(0 slots) -> error: {e}"),
    }
    match registry.get("search") {
        Ok(_) => println!("registry.get(search) -> unexpected ok"),
        Err(e) => println!("registry.get(search) -> error: {e}"),
    }
}
