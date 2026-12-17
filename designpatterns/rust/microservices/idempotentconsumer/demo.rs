//! Runnable demo of the Idempotent Consumer lesson: a redelivered message is
//! recognised by its id and its effect is applied only once.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_idempotentconsumer
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::idempotentconsumer::{
    ConsumerTransaction, IdempotentMessageConsumer, Message, RecordFirstConsumer,
};

/// Adds the message body to an account balance; fails on a non-number.
fn credit(m: &Message, tx: &mut ConsumerTransaction) -> Result<(), String> {
    let amount: i64 = m
        .body
        .parse()
        .map_err(|_| format!("bad amount {:?}", m.body))?;
    tx.put("acct", tx.get("acct") + amount);
    Ok(())
}

/// Delivers a message twice, a failing message that is retried successfully,
/// lets the dedup memory expire, and contrasts the buggy record-first version.
fn main() {
    println!("== Idempotent Consumer ==");

    let clock = ManualClock::new(0);
    let mut billing = match IdempotentMessageConsumer::new(credit, clock.clone(), 60_000) {
        Ok(c) => c,
        Err(e) => {
            println!("IdempotentMessageConsumer::new -> error: {e}");
            return;
        }
    };
    println!(
        "handle(m1 \"500\") -> {:?}",
        billing.handle(&Message::new("m1", "500"))
    );
    // The broker redelivers m1 (a lost ack): it is recognised and skipped.
    println!(
        "handle(m1 \"500\") again -> {:?}",
        billing.handle(&Message::new("m1", "500"))
    );
    println!(
        "value(acct) -> {}, duplicates {}",
        billing.value("acct"),
        billing.duplicates()
    );

    // A failing handler commits nothing and records nothing, so a retry works.
    println!(
        "handle(m2 \"abc\") -> {:?}",
        billing.handle(&Message::new("m2", "abc"))
    );
    println!(
        "handle(m2 \"250\") retry -> {:?}",
        billing.handle(&Message::new("m2", "250"))
    );
    println!("value(acct) -> {}", billing.value("acct"));

    // Ids are kept for the retention window only.
    println!("remembered() -> {}", billing.remembered());
    clock.advance(60_000);
    println!("advance 60000 ms; remembered() -> {}", billing.remembered());

    // The bug this lesson guards against: recording the id *before* the
    // effect. If the effect fails, the retry is wrongly treated as a duplicate.
    let mut buggy = RecordFirstConsumer::new(credit);
    println!(
        "record-first: handle(m2 \"abc\") -> {:?}",
        buggy.handle(&Message::new("m2", "abc"))
    );
    println!(
        "record-first: handle(m2 \"250\") retry -> {:?}",
        buggy.handle(&Message::new("m2", "250"))
    );
    println!(
        "record-first: value(acct) -> {} (the 250 was lost)",
        buggy.value("acct")
    );

    // Error path: a zero retention window is rejected.
    match IdempotentMessageConsumer::new(credit, clock.clone(), 0) {
        Ok(_) => println!("new(retention 0) -> unexpected ok"),
        Err(e) => println!("new(retention 0) -> error: {e}"),
    }
}
