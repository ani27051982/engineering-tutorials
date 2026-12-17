//! Runnable demo of the Dead Letter Queue lesson: a message that keeps failing
//! is moved aside after a few attempts so it can't block the queue.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_deadletterqueue
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use std::cell::Cell;

use designpatterns::microservices::deadletterqueue::{
    DeadLetterQueue, QueueMessage, RetryingConsumer, WorkQueue,
};

/// Drains a queue with a poison message, inspects the dead letter, fixes the
/// cause, redrives it, and shows the invalid configuration error.
fn main() {
    println!("== Dead Letter Queue ==");

    let mut queue = WorkQueue::new();
    let mut dlq = DeadLetterQueue::new();
    // Whether product "sku-9" exists yet; flipped later to show a redrive.
    let sku9_exists = Cell::new(false);
    let mut consumer = match RetryingConsumer::new(
        |m: &QueueMessage| {
            if m.body == "sku-9" && !sku9_exists.get() {
                Err("unknown product sku-9".to_string())
            } else {
                Ok(())
            }
        },
        3,
    ) {
        Ok(c) => c,
        Err(e) => {
            println!("RetryingConsumer::new -> error: {e}");
            return;
        }
    };

    queue.publish("m1", "sku-1");
    queue.publish("m2", "sku-9");
    queue.publish("m3", "sku-2");
    println!(
        "publish m1 sku-1, m2 sku-9, m3 sku-2 -> depth {}",
        queue.depth()
    );

    for d in consumer.drain(&mut queue, &mut dlq) {
        println!(
            "  {} attempt {} -> {}",
            d.message_id,
            d.attempt,
            d.outcome.as_str()
        );
    }
    // The poison message did not stop m3 from being processed.
    println!(
        "acked {:?}, queue depth {}, dlq size {}",
        consumer.acked(),
        queue.depth(),
        dlq.size()
    );
    for letter in dlq.entries() {
        println!(
            "  dead letter {} {:?}: {} after {} attempts",
            letter.message_id, letter.body, letter.reason, letter.attempts
        );
    }

    // After the cause is fixed, an operator redrives the dead letters.
    sku9_exists.set(true);
    println!(
        "product sku-9 created; redrive -> {} moved back",
        dlq.redrive(&mut queue)
    );
    // Redrive resets the attempt count, so the message gets a full set of tries.
    for d in consumer.drain(&mut queue, &mut dlq) {
        println!(
            "  {} attempt {} -> {}",
            d.message_id,
            d.attempt,
            d.outcome.as_str()
        );
    }
    println!("acked {:?}, dlq size {}", consumer.acked(), dlq.size());

    // Edge case: processing an empty queue returns None.
    println!(
        "process_next on empty queue -> {:?}",
        consumer.process_next(&mut queue, &mut dlq)
    );

    match RetryingConsumer::new(|_: &QueueMessage| Ok(()), 0) {
        Ok(_) => println!("RetryingConsumer::new(max 0) -> unexpected ok"),
        Err(e) => println!("RetryingConsumer::new(max 0) -> error: {e}"),
    }
}
